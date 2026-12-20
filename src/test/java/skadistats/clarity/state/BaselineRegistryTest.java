package skadistats.clarity.state;

import org.testng.annotations.Test;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.state.s2.S2TreeMapEntityState;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static skadistats.clarity.state.TestFields.intField;
import static skadistats.clarity.state.TestFields.named;
import static skadistats.clarity.state.TestFields.rootField;
import static skadistats.clarity.state.TestFields.serializer;

public class BaselineRegistryTest {

    private static final int ENTITY = 5;
    private static final int CLASS_A = 10;
    private static final int CLASS_B = 11;

    private static StringTable table() {
        return new StringTable("instancebaseline", 64, false, 0, 0, 0, false);
    }

    private static BaselineRegistry registry() {
        return new BaselineRegistry(table(), 16);
    }

    private static EntityState state() {
        return new S2TreeMapEntityState(rootField(serializer("Test", named("a", intField()))), 0);
    }

    @Test
    public void entityBaselineIsReturnedForMatchingClass() {
        var r = registry();
        var s = state();
        r.updateEntityBaseline(0, ENTITY, CLASS_A, s);
        assertSame(r.getEntityBaselineState(ENTITY, 1, CLASS_A), s);
    }

    @Test
    public void entityBaselineIsIgnoredForOtherClass() {
        var r = registry();
        r.updateEntityBaseline(0, ENTITY, CLASS_A, state());
        assertNull(r.getEntityBaselineState(ENTITY, 1, CLASS_B));
    }

    @Test
    public void entityBaselineSurvivesAlternateIndexReset() {
        var r = registry();
        var s = state();
        r.updateEntityBaseline(0, ENTITY, CLASS_A, s);
        r.updateEntityAlternateBaselineIndex(ENTITY, 3);
        assertNull(r.getEntityBaselineState(ENTITY, 1, CLASS_A));
        r.clearEntityAlternateBaselineIndex(ENTITY);
        assertSame(r.getEntityBaselineState(ENTITY, 1, CLASS_A), s);
    }

    @Test
    public void switchCarriesClassId() {
        var r = registry();
        var s = state();
        r.updateEntityBaseline(0, ENTITY, CLASS_A, s);
        r.switchEntityBaselines(1);
        assertSame(r.getEntityBaselineState(ENTITY, 0, CLASS_A), s);
        assertNull(r.getEntityBaselineState(ENTITY, 0, CLASS_B));
    }

    @Test
    public void clearEntityBaselinesKeepsAlternateIndex() {
        var r = registry();
        r.updateEntityBaseline(0, ENTITY, CLASS_A, state());
        r.updateEntityAlternateBaselineIndex(ENTITY, 3);
        r.clearEntityBaselines();
        assertEquals(r.getClassBaselineIndex(CLASS_A, ENTITY), 3);
        r.clearEntityAlternateBaselineIndex(ENTITY);
        assertNull(r.getEntityBaselineState(ENTITY, 1, CLASS_A));
    }

    @Test
    public void snapshotIsIndependentOfLaterChanges() {
        var table = table();
        var r = new BaselineRegistry(table, 16);
        var s = state();
        r.updateClassBaselineIndex(CLASS_A, 4);
        r.setClassBaselineState(4, s);
        r.updateEntityBaseline(0, ENTITY, CLASS_A, s);
        r.updateEntityAlternateBaselineIndex(ENTITY, 3);
        var snapshot = r.snapshot();

        r.updateClassBaselineIndex(CLASS_A, 9);
        r.markClassBaselineDirty(4);
        r.clearEntityAlternateBaselineIndex(ENTITY);
        r.updateEntityBaseline(0, ENTITY, CLASS_B, state());
        r = BaselineRegistry.fromSnapshot(snapshot, table);

        assertEquals(r.getClassBaselineIndex(CLASS_A, 0), 4);
        assertEquals(r.getClassBaselineIndex(CLASS_A, ENTITY), 3);
        assertSame(r.getClassBaselineState(4), s);
        r.clearEntityAlternateBaselineIndex(ENTITY);
        assertSame(r.getEntityBaselineState(ENTITY, 1, CLASS_A), s);
    }

    @Test
    public void registryFromSnapshotDoesNotChangeSnapshot() {
        var table = table();
        var r = new BaselineRegistry(table, 16);
        var s = state();
        r.updateClassBaselineIndex(CLASS_A, 4);
        r.updateEntityBaseline(0, ENTITY, CLASS_A, s);
        var snapshot = r.snapshot();

        var restored = BaselineRegistry.fromSnapshot(snapshot, table);
        restored.updateClassBaselineIndex(CLASS_A, 9);
        restored.clearEntityBaselines();
        restored.clear();

        assertEquals(snapshot.classBaselineIdx()[CLASS_A], 4);
        assertSame(snapshot.entityBaselineStateCache()[2 * ENTITY + 1], s);
        assertEquals(BaselineRegistry.fromSnapshot(snapshot, table).getClassBaselineIndex(CLASS_A, 0), 4);
    }

    @Test
    public void registryFromSnapshotUsesGivenBaselineTable() {
        var oldTable = table();
        var r = new BaselineRegistry(oldTable, 16);
        var snapshot = r.snapshot();

        var newTable = table();
        newTable.addEntry("3", ByteString.copyFromUtf8("data"));
        r = BaselineRegistry.fromSnapshot(snapshot, newTable);

        assertEquals(r.getClassBaselineData(0), ByteString.copyFromUtf8("data"));
    }

}
