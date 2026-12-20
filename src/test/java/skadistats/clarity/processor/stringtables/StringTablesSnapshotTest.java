package skadistats.clarity.processor.stringtables;

import org.testng.annotations.Test;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.protobuf.ByteString;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;

public class StringTablesSnapshotTest {

    private static StringTable table(String name, String... keys) {
        var table = new StringTable(name, null, false, 0, 0, 0, false);
        for (var key : keys) {
            table.addEntry(key, ByteString.copyFromUtf8(key + "-value"));
        }
        table.markInitialState();
        return table;
    }

    @Test
    void restoreKeepsIdentityAndDropsLaterChanges() {
        var tables = new StringTables();
        var baseline = table("instancebaseline", "a", "b");
        tables.onStringTableCreated(0, baseline);

        var snapshot = tables.snapshot();

        baseline.setValueForIndex(0, ByteString.copyFromUtf8("changed"));
        baseline.addEntry("c", null);
        var late = table("late", "x");
        tables.onStringTableCreated(1, late);

        tables.restore(snapshot);

        assertSame(baseline, tables.forId(0));
        assertSame(baseline, tables.forName("instancebaseline"));
        assertEquals(2, baseline.getEntryCount());
        assertEquals(ByteString.copyFromUtf8("a-value"), baseline.getValueByIndex(0));
        assertNull(tables.forId(1));
        assertNull(tables.forName("late"));
    }

    @Test
    void restoreReinstallsClearedTablesAndLeavesSnapshotUntouched() {
        var tables = new StringTables();
        tables.onStringTableCreated(0, table("t", "a"));
        var snapshot = tables.snapshot();

        tables.clearAllStringTables();
        tables.restore(snapshot);
        tables.forName("t").addEntry("b", null);
        tables.clearAllStringTables();
        tables.restore(snapshot);

        assertEquals(1, tables.forId(0).getEntryCount());
        assertEquals("a", tables.forId(0).getNameByIndex(0));
    }

    @Test
    void copyIsIndependentAndKeepsInitialState() {
        var original = table("t", "a");
        var copy = original.copy();
        original.addEntry("b", null);
        assertEquals(1, copy.getEntryCount());
        copy.addEntry("z", null);
        copy.reset();
        assertEquals(1, copy.getEntryCount());
    }

}
