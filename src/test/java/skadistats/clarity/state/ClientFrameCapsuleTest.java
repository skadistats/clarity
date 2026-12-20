package skadistats.clarity.state;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.s2.S2DTClass;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.state.s2.S2EntityState;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertTrue;
import static skadistats.clarity.state.TestFields.fp;
import static skadistats.clarity.state.TestFields.intField;
import static skadistats.clarity.state.TestFields.named;
import static skadistats.clarity.state.TestFields.rootField;
import static skadistats.clarity.state.TestFields.serializer;

public class ClientFrameCapsuleTest {

    private static final S2FieldPath FP = fp(0);

    @DataProvider
    public Object[][] impls() {
        return new Object[][]{{TestStateFactory.NESTED_ARRAY}, {TestStateFactory.TREE_MAP}, {TestStateFactory.FLAT}};
    }

    private static void write(EntityState s, int v) {
        ((S2EntityState) s).applyMutation(FP, new StateMutation.WriteValue(v));
    }

    private static int read(EntityState s) {
        return EntityState.getValueForFieldPath(s, FP);
    }

    @Test(dataProvider = "impls")
    public void capsuleHoldsPlainValuesAndIndependentStates(String impl) {
        var root = rootField(serializer("Test", named("a", intField())));
        var dtClass = new S2DTClass(root);
        dtClass.setClassId(7);
        var entity = new Entity(3, 5, 99, dtClass);
        var state = TestStateFactory.of(impl).create(root, 0);
        write(state, 11);
        entity.setState(state);
        entity.setExistent(true);
        entity.setActive(true);
        entity.setSpawnGroupHandle(42);
        var frame = new ClientFrame(8);
        frame.setEntity(entity);

        var capsule = frame.createCapsule();

        write(state, 12);
        entity.setActive(false);
        entity.setExistent(false);
        entity.setSpawnGroupHandle(1);
        frame.removeEntity(entity);

        assertEquals(capsule.getUid(3), entity.getUid());
        assertTrue(capsule.isExistent(3));
        assertTrue(capsule.isActive(3));
        assertEquals(capsule.getSpawnGroupHandle(3), 42);
        assertNotSame(capsule.getState(3), state);
        assertEquals(read(capsule.getState(3)), 11);
        assertFalse(capsule.isExistent(2));
        assertEquals(capsule.getUid(2), -1L);
    }

}
