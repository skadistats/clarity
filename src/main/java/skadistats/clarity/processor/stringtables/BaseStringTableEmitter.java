package skadistats.clarity.processor.stringtables;

import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.event.EventListener;
import skadistats.clarity.event.Initializer;
import skadistats.clarity.event.Insert;
import skadistats.clarity.event.InsertEvent;
import skadistats.clarity.event.UsagePoint;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.reader.OnMessage;
import skadistats.clarity.processor.reader.OnReset;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.processor.runner.SnapshotSupport;
import skadistats.clarity.wire.shared.demo.proto.Demo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Base class of the engine specific string table emitters; internal. */
public class BaseStringTableEmitter implements SnapshotSupport {

    protected static final int MAX_NAME_LENGTH = BitStream.MAX_STRING_LENGTH;

    protected static final int KEY_HISTORY_BITS = 5;
    protected static final int KEY_HISTORY_SIZE = (1 << KEY_HISTORY_BITS);
    protected static final int KEY_HISTORY_MASK = (KEY_HISTORY_SIZE - 1);

    protected int numTables = 0;

    private final Set<String> requestedTables = new HashSet<>();
    private Set<String> updateEventTables = new HashSet<>();

    private final Map<String, Demo.CDemoStringTables.table_t> resetStringTables = new TreeMap<>();

    @Insert
    protected StringTables stringTables;

    @InsertEvent
    private OnStringTableEntry.Event updateEvent;
    @InsertEvent
    protected OnStringTableCreated.Event evCreated;
    @InsertEvent
    protected OnStringTableClear.Event evClear;

    private final List<Runnable> updateEntryEvents = new ArrayList<>();

    @Initializer(UsesStringTable.class)
    public void initStringTableUsage(final UsagePoint<UsesStringTable> usagePoint) {
        requestedTables.add(usagePoint.getAnnotation().value());
    }

    @Initializer(OnStringTableEntry.class)
    public void initStringTableEntryEvent(final EventListener<OnStringTableEntry> eventListener) {
        final var tableName = eventListener.getAnnotation().value();
        requestedTables.add(tableName);
        if ("*".equals(tableName)) {
            updateEventTables = requestedTables;
        } else {
            updateEventTables.add(tableName);
        }
        if (!"*".equals(tableName)) {
            eventListener.setFilter((OnStringTableEntry.Filter) (t, index, key, value) -> t.getName().equals(tableName));
        }
    }

    protected boolean isProcessed(String tableName) {
        return requestedTables.contains("*") || requestedTables.contains(tableName);
    }

    protected void queueUpdateEntryEvent(StringTable table, int index, String name, ByteString value) {
        updateEntryEvents.add(() -> updateEvent.raise(table, index, name, value));
    }

    protected void raiseUpdateEntryEvents() {
        updateEntryEvents.forEach(Runnable::run);
        updateEntryEvents.clear();
    }

    @OnReset
    public void onReset(Demo.CDemoStringTables packet, ResetPhase phase) {
        if (phase == ResetPhase.CLEAR) {
            resetStringTables.clear();
            for (var table : stringTables.byName.values()) {
                table.reset();
            }
        } else if (phase == ResetPhase.ACCUMULATE) {
            for (var tt : packet.getTablesList()) {
                if (!stringTables.byName.containsKey(tt.getTableName())) {
                    continue;
                }
                resetStringTables.put(tt.getTableName(), tt);
            }
        } else if (phase == ResetPhase.APPLY) {
            for (var table : stringTables.byName.values()) {
                var tt = resetStringTables.get(table.getName());
                if (tt != null) {
                    applyFullStringTables(table, tt);
                    raiseEntryEventsForAllEntries(table);
                }
            }
        }
    }

    @OnMessage(Demo.CDemoStringTables.class)
    public void onStringTables(Demo.CDemoStringTables packet) {
        for (var tt : packet.getTablesList()) {
            var table = stringTables.byName.get(tt.getTableName());
            if (table == null) {
                continue;
            }
            applyFullStringTables(table, tt);
            raiseEntryEventsForAllEntries(table);
        }
    }

    private void raiseEntryEventsForAllEntries(StringTable table) {
        for (var i = 0; i < table.getEntryCount(); i++) {
            queueUpdateEntryEvent(table, i, table.getNameByIndex(i), table.getValueByIndex(i));
        }
        raiseUpdateEntryEvents();
    }

    @Override
    public Object snapshot() {
        return new Snapshot(numTables, stringTables.snapshot());
    }

    /** Installs the snapshot's tables, then raises the entry events of all their entries, as a full table reset does. */
    @Override
    public void restore(Object snapshot) {
        var s = (Snapshot) snapshot;
        numTables = s.numTables;
        stringTables.restore(s.tables);
        for (var table : stringTables.byName.values()) {
            raiseEntryEventsForAllEntries(table);
        }
    }

    @Override
    public RestoreOrder restoreOrder() {
        return RestoreOrder.STRING_TABLES;
    }

    private record Snapshot(int numTables, Map<Integer, StringTable> tables) {
    }

    private void applyFullStringTables(StringTable table, Demo.CDemoStringTables.table_t tt) {
        var ic = tt.getItemsCount();
        var ec = table.getEntryCount();

        if (ic < ec) {
            throw new UnsupportedOperationException("removing entries is not supported");
        }

        for (var i = 0; i < ec; i++) {
            var it = tt.getItems(i);
            assert(Objects.equals(it.getStr(), table.getNameByIndex(i)));
            if (it.hasData()) {
                table.setValueForIndex(i, it.getData());
            }
        }

        for (var i = ec; i < ic; i++) {
            var it = tt.getItems(i);
            table.addEntry(it.getStr(), it.getData());
        }
    }

}
