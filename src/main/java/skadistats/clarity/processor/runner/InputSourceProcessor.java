package skadistats.clarity.processor.runner;

import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.protobuf.GeneratedMessage;
import skadistats.clarity.protobuf.ZeroCopy;
import org.slf4j.Logger;
import skadistats.clarity.LogChannel;
import skadistats.clarity.engine.EngineType;
import skadistats.clarity.event.EventListener;
import skadistats.clarity.event.Initializer;
import skadistats.clarity.event.Insert;
import skadistats.clarity.event.InsertEvent;
import skadistats.clarity.event.Provides;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.logger.PrintfLoggerFactory;
import skadistats.clarity.processor.packet.PacketReader;
import skadistats.clarity.processor.packet.UsesPacketReader;
import skadistats.clarity.processor.reader.OnFullPacket;
import skadistats.clarity.processor.reader.OnMessage;
import skadistats.clarity.processor.reader.OnMessageContainer;
import skadistats.clarity.processor.reader.OnPostEmbeddedMessage;
import skadistats.clarity.processor.reader.OnReset;
import skadistats.clarity.processor.reader.PacketInstance;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.source.Source;
import skadistats.clarity.wire.Packet;
import skadistats.clarity.wire.shared.common.proto.CommonNetMessages;
import skadistats.clarity.wire.shared.demo.proto.Demo;

import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Reads packets from the input source and raises the message events.
 * <p>
 * Provides {@link OnMessageContainer}, {@link OnMessage}, {@link OnPostEmbeddedMessage}, {@link OnReset} and
 * {@link OnFullPacket}. Only available with {@link FileRunner}. Top-level messages that nobody listens to are
 * skipped without parsing; embedded messages are unpacked from their containers. User messages are unpacked
 * only if a listener for a user message class (or for any message) exists. Each unknown message kind is logged once.
 */
@Provides(value = {OnMessageContainer.class, OnMessage.class, OnPostEmbeddedMessage.class, OnReset.class, OnFullPacket.class}, runnerClass = {FileRunner.class})
@UsesPacketReader
class InputSourceProcessor {

    private static final Logger log = PrintfLoggerFactory.getLogger(LogChannel.runner);

    private static final int MAX_CACHED_KIND = 1 << 16;
    private static final int COMPUTED = 1;
    private static final int UNKNOWN = 2;
    private static final int ON_MESSAGE = 4;
    private static final int POST_EMBEDDED = 8;
    private static final int USER_MESSAGE = 16;

    private boolean unpackUserMessages = false;
    private byte[] kindFlags = new byte[1024];
    @SuppressWarnings("unchecked")
    private Class<? extends GeneratedMessage>[] kindClass = new Class[1024];

    @Insert
    private Context ctx;
    @Insert
    private EngineType engineType;
    @Insert
    private PacketReader packetReader;

    @InsertEvent
    private OnReset.Event evReset;
    @InsertEvent
    private OnFullPacket.Event evFull;
    @InsertEvent
    private OnMessageContainer.Event evMessageContainer;
    @InsertEvent
    private OnMessage.Event evOnMessage;
    @InsertEvent
    private OnPostEmbeddedMessage.Event evOnPostEmbeddedMessage;

    private final Set<Integer> alreadyLoggedUnknowns = new HashSet<>();

    /** Internal: enables user message unpacking if a user message is listened to. */
    @Initializer(OnMessage.class)
    public void initOnMessageListener(final EventListener<OnMessage> listener) {
        var messageClass = listener.getAnnotation().value();
        unpackUserMessages |= messageClass == GeneratedMessage.class || engineType.isUserMessage(messageClass);
    }

    /** Internal: enables user message unpacking if a user message is listened to. */
    @Initializer(OnPostEmbeddedMessage.class)
    public void initOnPostEmbeddedMessageListener(final EventListener<OnPostEmbeddedMessage> listener) {
        var messageClass = listener.getAnnotation().value();
        unpackUserMessages |= messageClass == GeneratedMessage.class || engineType.isUserMessage(messageClass);
    }

    /** Internal: filters container listeners by container class. */
    @Initializer(OnMessageContainer.class)
    public void initOnMessageContainerListener(final EventListener<OnMessageContainer> listener) {
        var containerClass = listener.getAnnotation().value();
        if (containerClass != GeneratedMessage.class) {
            listener.setFilter((OnMessageContainer.Filter) (clazz, bytes) -> containerClass.isAssignableFrom(clazz));
        }
    }

    private void logUnknownMessage(String where, int type) {
        var hash = (where.hashCode() * 31 + engineType.hashCode()) * 31 + type;
        if (!alreadyLoggedUnknowns.contains(hash)) {
            alreadyLoggedUnknowns.add(hash);
            log.warn("unknown %s message of kind %s/%d. Please report this in the corresponding issue: https://github.com/skadistats/clarity/issues/58", where, engineType, type);
        }
    }

    /**
     * Main loop: reads the packets of the source one by one, asking the loop controller before each packet what to
     * do (continue, seek, reset phases, break). Raises the reset events for the phases requested by the
     * controller.
     *
     * @param src the source to read from
     * @param ctl the loop controller
     * @throws Exception if reading or parsing fails
     */
    @OnInputSource
    public void processSource(Source src, LoopController ctl) throws Exception {

        ByteString resetFullPacketData = null;

        int offset;

        PacketInstance<?> pi;
        LoopController.Command loopCtl;

        main:
        while (true) {
            offset = src.getPosition();
            try {
                pi = engineType.getNextPacketInstance(src);
            } catch (EOFException e) {
                pi = PacketInstance.EOF;
            }
            loopctl:
            while (true) {
                loopCtl = ctl.doLoopControl(pi.getTick(), offset);
                switch (loopCtl) {
                    case RESET_START:
                        evReset.raise(null, ResetPhase.START);
                        continue loopctl;
                    case RESET_CLEAR:
                        evReset.raise(null, ResetPhase.CLEAR);
                        continue loopctl;
                    case RESET_ACCUMULATE:
                        // accumulate a single string table change
                        break loopctl;
                    case RESET_APPLY:
                        // apply string table changes
                        evReset.raise(null, ResetPhase.APPLY);
                        if (resetFullPacketData != null) {
                            // apply full packet for entities
                            evMessageContainer.raise(Demo.CDemoFullPacket.class, resetFullPacketData);
                            resetFullPacketData = null;
                        }
                        continue loopctl;
                    case RESET_COMPLETE:
                        evReset.raise(null, ResetPhase.COMPLETE);
                        continue loopctl;
                    case FALLTHROUGH:
                        if (pi.getTick() != Integer.MAX_VALUE) {
                            break loopctl;
                        }
                        // if at end, fallthrough is a break from main
                    case BREAK:
                        break main;
                    case CONTINUE:
                        continue main;
                    case AGAIN:
                        continue loopctl;
                }
            }

            var messageClass = pi.getMessageClass();
            if (messageClass == null) {
                logUnknownMessage("top level", pi.getKind());
                pi.skip();
            } else if (messageClass == Demo.CDemoPacket.class) {
                var message = (Demo.CDemoPacket) pi.parse();
                evMessageContainer.raise(Demo.CDemoPacket.class, message.getData());
            } else if (engineType.isSendTablesContainer() && messageClass == Demo.CDemoSendTables.class) {
                var message = (Demo.CDemoSendTables) pi.parse();
                evMessageContainer.raise(Demo.CDemoSendTables.class, message.getData());
            } else if (messageClass == Demo.CDemoFullPacket.class) {
                if (ctl.tracksResetPackets()) {
                    ctl.markResetRelevantPacket(pi.getTick(), pi.getResetRelevantKind(), offset);
                }
                var trackFullPacket = ctl.tracksResetPackets() && evReset.isListenedTo();
                if (evFull.isListenedTo() || trackFullPacket) {
                    var message = (Demo.CDemoFullPacket) pi.parse();
                    evFull.raise(message);
                    if (trackFullPacket) {
                        switch (loopCtl) {
                            case RESET_ACCUMULATE:
                                evReset.raise(message.getStringTable(), ResetPhase.ACCUMULATE);
                                resetFullPacketData = message.getPacket().getData();
                                break;
                        }
                    }
                } else {
                    pi.skip();
                }
            } else {
                var isStringTables = messageClass == Demo.CDemoStringTables.class;
                var isSyncTick = messageClass == Demo.CDemoSyncTick.class;
                var resetRelevant = ctl.tracksResetPackets() && (isStringTables || isSyncTick);
                if (isSyncTick) {
                    ctl.setSyncTickSeen(true);
                }
                if (evOnMessage.isListenedTo(messageClass) || resetRelevant) {
                    var message = pi.parse();
                    evOnMessage.raise(message);
                    if (resetRelevant) {
                        ctl.markResetRelevantPacket(pi.getTick(), pi.getResetRelevantKind(), offset);
                        if (isStringTables) {
                            switch (loopCtl) {
                                case RESET_ACCUMULATE:
                                    evReset.raise((Demo.CDemoStringTables) message, ResetPhase.ACCUMULATE);
                                    break;
                            }
                        }
                    }
                } else {
                    pi.skip();
                }
            }
        }
    }

    /**
     * Unpacks the embedded messages of a container and raises {@link OnMessage} and {@link OnPostEmbeddedMessage}
     * for those that are listened to. Unknown embedded kinds are skipped.
     *
     * @param containerClass the class of the container message
     * @param bytes the container payload
     * @throws IOException if an embedded message has an invalid size
     */
    @OnMessageContainer
    public void processEmbedded(Class<? extends GeneratedMessage> containerClass, ByteString bytes) throws IOException {
        var bs = BitStream.createBitStream(bytes);
        while (bs.remaining() >= 8) {
            var kind = engineType.readEmbeddedKind(bs);
            if (kind == 0) {
                // this seems to happen with console recorded replays
                break;
            }
            var size = bs.readVarUInt();
            if (size < 0 || bs.remaining() < size * 8) {
                throw new IOException(
                        String.format("invalid embedded packet size: got %d remaining bits, but size is %d bits.", bs.remaining(), size * 8)
                );
            }
            Class<? extends GeneratedMessage> messageClass;
            int flags;
            if (kind > 0 && kind < MAX_CACHED_KIND) {
                if (kind >= kindFlags.length) {
                    kindFlags = Arrays.copyOf(kindFlags, Math.max(kind + 1, kindFlags.length * 2));
                    kindClass = Arrays.copyOf(kindClass, kindFlags.length);
                }
                flags = kindFlags[kind];
                if (flags == 0) {
                    kindClass[kind] = engineType.embeddedPacketClassForKind(kind);
                    flags = computeKindFlags(kindClass[kind]);
                    kindFlags[kind] = (byte) flags;
                }
                messageClass = kindClass[kind];
            } else {
                messageClass = engineType.embeddedPacketClassForKind(kind);
                flags = computeKindFlags(messageClass);
            }
            if ((flags & UNKNOWN) != 0) {
                logUnknownMessage("embedded", kind);
                bs.skip(size * 8);
            } else if ((flags & (ON_MESSAGE | POST_EMBEDDED | USER_MESSAGE)) != 0) {
                var subMessage = Packet.parse(messageClass, ZeroCopy.wrap(packetReader.readFromBitStream(bs, size * 8)));
                if ((flags & ON_MESSAGE) != 0) {
                    evOnMessage.raise(subMessage);
                }
                if ((flags & USER_MESSAGE) != 0) {
                    var userMessage = (CommonNetMessages.CSVCMsg_UserMessage) subMessage;
                    var umClazz = engineType.userMessagePacketClassForKind(userMessage.getMsgType());
                    if (umClazz == null) {
                        logUnknownMessage("usermessage", userMessage.getMsgType());
                    } else {
                        evOnMessage.raise(Packet.parse(umClazz, userMessage.getMsgData()));
                    }
                }
                if ((flags & POST_EMBEDDED) != 0) {
                    evOnPostEmbeddedMessage.raise(subMessage, bs);
                }
            } else {
                bs.skip(size * 8);
            }
        }
    }

    private int computeKindFlags(Class<? extends GeneratedMessage> messageClass) {
        if (messageClass == null) {
            return COMPUTED | UNKNOWN;
        }
        var flags = COMPUTED;
        if (evOnMessage.isListenedTo(messageClass)) {
            flags |= ON_MESSAGE;
        }
        if (evOnPostEmbeddedMessage.isListenedTo(messageClass)) {
            flags |= POST_EMBEDDED;
        }
        if (unpackUserMessages && messageClass == CommonNetMessages.CSVCMsg_UserMessage.class) {
            flags |= USER_MESSAGE;
        }
        return flags;
    }

}
