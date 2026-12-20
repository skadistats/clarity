package skadistats.clarity.state;

import org.testng.annotations.Test;
import skadistats.clarity.model.StringTable;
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

    private static BaselineRegistry registry() {
        var table = new StringTable("instancebaseline", 64, false, 0, 0, 0, false);
        return new BaselineRegistry(table, 16);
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

}
