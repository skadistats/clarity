package skadistats.clarity.state;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.model.Vector;
import skadistats.clarity.model.s1.PropFlag;
import skadistats.clarity.model.s1.PropType;
import skadistats.clarity.model.s1.ReceiveProp;
import skadistats.clarity.model.s1.S1DTClass;
import skadistats.clarity.model.s1.S1FieldPath;
import skadistats.clarity.model.s1.SendProp;
import skadistats.clarity.model.s1.SendTable;
import skadistats.clarity.state.s1.S1EntityState;
import skadistats.clarity.state.s1.S1EntityStateType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotSame;

public class S1EntityStateSnapshotTest {

    private static final SendTable TABLE = new SendTable("DT_Test", List.of());
    private static final int PROPS = 6;

    @DataProvider(name = "types")
    public Object[][] types() {
        var rows = new ArrayList<Object[]>();
        for (var type : S1EntityStateType.values()) {
            rows.add(new Object[]{type});
        }
        return rows.toArray(new Object[0][]);
    }

    private static SendProp sp(PropType type, String name, int numBits, int flags, int numElements, SendProp template) {
        return new SendProp(TABLE, template, type.ordinal(), name, flags, 0, "DT_Test", numElements, 0f, 1f, numBits);
    }

    private static S1DTClass dtClass() {
        var inner = sp(PropType.INT, "_inner", 32, 0, 0, null);
        var props = new SendProp[]{
                sp(PropType.INT, "i", 32, 0, 0, null),
                sp(PropType.INT64, "l", 64, 0, 0, null),
                sp(PropType.FLOAT, "f", 32, PropFlag.NO_SCALE, 0, null),
                sp(PropType.VECTOR, "v", 32, PropFlag.NO_SCALE, 0, null),
                sp(PropType.STRING, "s", 0, 0, 0, null),
                sp(PropType.ARRAY, "a", 0, 0, 4, inner)
        };
        var rps = new ReceiveProp[props.length];
        for (var i = 0; i < props.length; i++) {
            rps[i] = new ReceiveProp(props[i], props[i].getVarName());
        }
        var dt = new S1DTClass("DT_Test", TABLE);
        dt.setReceiveProps(rps);
        return dt;
    }

    private static S1EntityState create(S1EntityStateType type) {
        return (S1EntityState) type.createState(dtClass());
    }

    private static S1FieldPath fp(int idx) {
        return new S1FieldPath(idx);
    }

    private static void populate(S1EntityState s) {
        s.write(fp(0), 7);
        s.write(fp(1), 9_999_999_999L);
        s.write(fp(2), 1.5f);
        s.write(fp(3), new Vector(1f, 2f, 3f));
        s.write(fp(4), "hello");
        s.write(fp(5), new Object[]{1, 2, 3});
    }

    private static void mutate(S1EntityState s) {
        s.write(fp(0), -1);
        s.write(fp(1), 5L);
        s.write(fp(2), -2.5f);
        s.write(fp(3), new Vector(9f, 8f, 7f));
        s.write(fp(4), "mutated");
        s.write(fp(5), new Object[]{4, 5});
    }

    private static List<Object> dump(S1EntityState s) {
        var values = new ArrayList<Object>();
        for (var i = 0; i < PROPS; i++) {
            Object v = s.getValueForFieldPath(fp(i));
            values.add(v instanceof Object[] a ? Arrays.asList(a) : v);
        }
        return values;
    }

    @Test(dataProvider = "types")
    public void mutatingLiveStateDoesNotAffectSnapshot(S1EntityStateType type) {
        var live = create(type);
        populate(live);
        var expected = dump(live);
        var snapshot = live.copy();

        mutate(live);

        assertEquals(dump((S1EntityState) snapshot), expected);
    }

    @Test(dataProvider = "types")
    public void restoringTwiceYieldsIdenticalState(S1EntityStateType type) {
        var live = create(type);
        populate(live);
        var expected = dump(live);
        var snapshot = live.copy();

        mutate(live);
        var restored1 = (S1EntityState) snapshot.copy();
        mutate(live);
        var restored2 = (S1EntityState) snapshot.copy();

        assertNotSame(restored1, restored2);
        assertEquals(dump(restored1), expected);
        assertEquals(dump(restored2), expected);
    }

    @Test(dataProvider = "types")
    public void mutatingRestoredStateDoesNotChangeSnapshot(S1EntityStateType type) {
        var live = create(type);
        populate(live);
        var expected = dump(live);
        var snapshot = live.copy();

        var restored = (S1EntityState) snapshot.copy();
        mutate(restored);

        assertEquals(dump((S1EntityState) snapshot), expected);
        assertEquals(dump((S1EntityState) snapshot.copy()), expected);
    }

}
