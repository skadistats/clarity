package skadistats.clarity.processor.modifiers;

import org.slf4j.Logger;
import skadistats.clarity.LogChannel;
import skadistats.clarity.event.Insert;
import skadistats.clarity.logger.PrintfLoggerFactory;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.stringtables.OnStringTableClear;
import skadistats.clarity.processor.stringtables.OnStringTableEntry;
import skadistats.clarity.processor.stringtables.OnStringTableTruncated;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.protobuf.GeneratedMessage;
import skadistats.clarity.protobuf.InvalidProtocolBufferException;
import skadistats.clarity.protobuf.ZeroCopy;

/**
 * Base class of the engine specific modifier emitters; internal. An entry that fails to parse is logged with a hex
 * dump and used as an incomplete message.
 */
public abstract class BaseModifierEmitter {

    private static final Logger log = PrintfLoggerFactory.getLogger(LogChannel.modifiers);

    private static final int WIRETYPE_VARINT = 0;
    private static final int WIRETYPE_FIXED64 = 1;
    private static final int WIRETYPE_LENGTH_DELIMITED = 2;
    private static final int WIRETYPE_FIXED32 = 5;

    @Insert
    protected Modifiers modifiers;

    /**
     * Builds the modifier of a table entry.
     *
     * @return the modifier, or {@code null} if the entry marks the modifier as removed
     */
    protected abstract Modifier create(int slot, byte[] bytes);

    /** Event handler bound by the runtime; not for direct use. */
    @OnStringTableEntry("ActiveModifiers")
    public final void onTableEntry(StringTable table, int index, String key, ByteString value) {
        handleEntry(index, value);
    }

    /** Event handler bound by the runtime; not for direct use. */
    @OnStringTableTruncated("ActiveModifiers")
    public final void onTableTruncated(StringTable table, int entryCount) {
        modifiers.truncate(entryCount);
    }

    /** Event handler bound by the runtime; not for direct use. */
    @OnStringTableClear
    public final void onTablesCleared() {
        modifiers.truncate(0);
    }

    private void handleEntry(int slot, ByteString value) {
        if (value == null || value.isEmpty()) {
            modifiers.clear(slot);
            return;
        }
        var bytes = ZeroCopy.extract(value);
        var old = modifiers.getInSlot(slot);
        if (old != null && renewIfUnchanged(old, bytes)) {
            return;
        }
        var modifier = create(slot, bytes);
        if (modifier != null) {
            modifiers.put(modifier);
        } else {
            modifiers.clear(slot);
        }
    }

    /** Parses an entry's bytes; an entry that fails to parse is logged and yields the incomplete message. */
    protected static <T extends GeneratedMessage> T parse(String messageName, Parser<T> parser, byte[] bytes) {
        try {
            return parser.parse(bytes);
        } catch (InvalidProtocolBufferException ex) {
            @SuppressWarnings("unchecked")
            var partial = (T) ex.getUnfinishedMessage();
            logParseFailure(messageName, partial, bytes);
            return partial;
        }
    }

    protected interface Parser<T extends GeneratedMessage> {
        T parse(byte[] bytes) throws InvalidProtocolBufferException;
    }

    private static void logParseFailure(String messageName, GeneratedMessage partial, byte[] bytes) {
        log.error("failed to parse %s, returning incomplete message. Only %d/%d bytes parsed.", messageName, partial.getSerializedSize(), bytes.length);
        for (var line : formatHexDump(bytes).split("\n")) {
            log.info("%s", line);
        }
    }

    private static String formatHexDump(byte[] array) {
        var builder = new StringBuilder();
        for (var rowOffset = 0; rowOffset < array.length; rowOffset += 16) {
            builder.append(String.format("%06d:  ", rowOffset));
            for (var index = rowOffset; index < Math.min(rowOffset + 16, array.length); index++) {
                builder.append(String.format("%02x ", array[index]));
            }
            builder.append(String.format("%n"));
        }
        return builder.toString();
    }

    /**
     * Handles a renewal-only rewrite of the entry in the slot.
     *
     * @return true if {@code bytes} equal the bytes of the modifier {@code old} outside its renewal time, in which
     *         case the modifier was renewed without parsing
     */
    protected boolean renewIfUnchanged(Modifier old, byte[] bytes) {
        var offset = old.getRenewalOffset();
        if (!old.sameOutsideRenewal(bytes, offset)) {
            return false;
        }
        if (offset < 0) {
            return true;
        }
        var renewal = readFloat(bytes, offset);
        if (Float.floatToRawIntBits(renewal) != Float.floatToRawIntBits(old.getLastAppliedTime())) {
            modifiers.renew(old.renewed(renewal, bytes));
        }
        return true;
    }

    protected static float readFloat(byte[] bytes, int offset) {
        return Float.intBitsToFloat(
                (bytes[offset] & 0xff)
                        | (bytes[offset + 1] & 0xff) << 8
                        | (bytes[offset + 2] & 0xff) << 16
                        | (bytes[offset + 3] & 0xff) << 24);
    }

    /**
     * Walks the wire format of a message.
     *
     * @return the offset of the four value bytes of the fixed32 field {@code fieldNumber}, or -1 if it is absent
     */
    protected static int findFixed32(byte[] bytes, int fieldNumber) {
        var pos = 0;
        while (pos < bytes.length) {
            var tag = 0;
            for (var shift = 0; pos < bytes.length; shift += 7) {
                var b = bytes[pos++];
                tag |= (b & 0x7f) << shift;
                if (b >= 0) {
                    break;
                }
            }
            switch (tag & 7) {
                case WIRETYPE_VARINT:
                    while (pos < bytes.length && bytes[pos++] < 0) {
                    }
                    break;
                case WIRETYPE_FIXED64:
                    pos += 8;
                    break;
                case WIRETYPE_LENGTH_DELIMITED:
                    var length = 0;
                    for (var shift = 0; pos < bytes.length; shift += 7) {
                        var b = bytes[pos++];
                        length |= (b & 0x7f) << shift;
                        if (b >= 0) {
                            break;
                        }
                    }
                    pos += length;
                    break;
                case WIRETYPE_FIXED32:
                    if (tag >>> 3 == fieldNumber) {
                        return pos + 4 <= bytes.length ? pos : -1;
                    }
                    pos += 4;
                    break;
                default:
                    return -1;
            }
        }
        return -1;
    }

}
