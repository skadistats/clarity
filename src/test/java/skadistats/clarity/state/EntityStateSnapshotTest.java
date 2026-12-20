package skadistats.clarity.state;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.Vector;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.model.s2.field.PolymorphicPointerField;
import skadistats.clarity.state.s2.S2EntityState;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotSame;
import static skadistats.clarity.state.TestFields.*;

public class EntityStateSnapshotTest {

    @DataProvider(name = "impls")
    public Object[][] impls() {
        return new Object[][] {
            {TestStateFactory.NESTED_ARRAY},
            {TestStateFactory.TREE_MAP},
            {TestStateFactory.FLAT},
        };
    }

    private record Fixture(EntityState state, PolymorphicPointerField ppf, Serializer innerA, Serializer innerB) {}

    private static Fixture fixture(String impl) {
        var element = serializer("E", named("x", intField()), named("s", stringField()));
        var innerA = serializer("A", named("x", intField()), named("s", stringField()));
        var innerB = serializer("B", named("y", intField()));
        var ppf = polymorphicPointerField(innerA, innerB);
        var root = serializer("Root",
                named("i", intField()),
                named("str", stringField()),
                named("vec", vectorField(3)),
                named("arr", arrayField(intField(), 3)),
                named("list", vectorFieldOf(intField())),
                named("elems", vectorFieldOf(serializerField(element))),
                named("ptr", ppf));
        var state = TestStateFactory.of(impl).create(rootField(root), 1024);
        return new Fixture(state, ppf, innerA, innerB);
    }

    private static void write(EntityState s, S2FieldPath fp, Object v) {
        ((S2EntityState) s).applyMutation(fp, new StateMutation.WriteValue(v));
    }

    private static void resize(EntityState s, S2FieldPath fp, int n) {
        ((S2EntityState) s).applyMutation(fp, new StateMutation.ResizeVector(n));
    }

    private static void switchPtr(Fixture f, Serializer ser) {
        ((S2EntityState) f.state).applyMutation(fp(6), new StateMutation.SwitchPolymorphicPointer(f.ppf.getPointerId(), ser));
    }

    private static void populate(Fixture f) {
        var s = f.state;
        write(s, fp(0), 7);
        write(s, fp(1), "hello");
        write(s, fp(2), new Vector(1f, 2f, 3f));
        write(s, fp(3, 0), 1);
        write(s, fp(3, 2), 3);
        resize(s, fp(4), 3);
        write(s, fp(4, 0), 10);
        write(s, fp(4, 2), 30);
        resize(s, fp(5), 2);
        write(s, fp(5, 0, 0), 100);
        write(s, fp(5, 0, 1), "e0");
        write(s, fp(5, 1, 0), 101);
        write(s, fp(5, 1, 1), "e1");
        switchPtr(f, f.innerA);
        write(s, fp(6, 0), 55);
        write(s, fp(6, 1), "ptr");
    }

    private static void mutate(Fixture f) {
        var s = f.state;
        write(s, fp(0), -1);
        write(s, fp(1), "mutated");
        write(s, fp(2), new Vector(9f, 8f, 7f));
        write(s, fp(3, 1), 99);
        resize(s, fp(4), 6);
        write(s, fp(4, 5), 66);
        resize(s, fp(5), 4);
        write(s, fp(5, 3, 0), 303);
        write(s, fp(5, 3, 1), "e3");
        write(s, fp(5, 0, 1), "e0-changed");
        switchPtr(f, f.innerB);
        write(s, fp(6, 0), 77);
    }

    private static void shrink(Fixture f) {
        resize(f.state, fp(4), 1);
        resize(f.state, fp(5), 1);
    }

    private static Map<String, Object> dump(EntityState s) {
        var map = new LinkedHashMap<String, Object>();
        var it = s.fieldPathIterator();
        while (it.hasNext()) {
            FieldPath fp = it.next();
            map.put(fp.toString(), EntityState.getValueForFieldPath(s, fp));
        }
        return map;
    }

    @Test(dataProvider = "impls")
    public void mutatingLiveStateDoesNotAffectSnapshot(String impl) {
        var f = fixture(impl);
        populate(f);
        var expected = dump(f.state);
        var snapshot = f.state.copy();

        mutate(f);

        assertEquals(dump(snapshot), expected);
    }

    @Test(dataProvider = "impls")
    public void shrinkingLiveStateDoesNotAffectSnapshot(String impl) {
        var f = fixture(impl);
        populate(f);
        var expected = dump(f.state);
        var snapshot = f.state.copy();

        shrink(f);

        assertEquals(dump(snapshot), expected);
    }

    @Test(dataProvider = "impls")
    public void restoringTwiceYieldsIdenticalState(String impl) {
        var f = fixture(impl);
        populate(f);
        var expected = dump(f.state);
        var snapshot = f.state.copy();

        mutate(f);
        var restored1 = snapshot.copy();
        shrink(f);
        var restored2 = snapshot.copy();

        assertNotSame(restored1, restored2);
        assertEquals(dump(restored1), expected);
        assertEquals(dump(restored2), expected);
    }

    @Test(dataProvider = "impls")
    public void mutatingRestoredStateDoesNotChangeSnapshot(String impl) {
        var f = fixture(impl);
        populate(f);
        var expected = dump(f.state);
        var snapshot = f.state.copy();

        var restored = new Fixture(snapshot.copy(), f.ppf, f.innerA, f.innerB);
        mutate(restored);
        var again = new Fixture(snapshot.copy(), f.ppf, f.innerA, f.innerB);
        shrink(again);

        assertEquals(dump(snapshot), expected);
        assertEquals(dump(snapshot.copy()), expected);
    }

    @Test(dataProvider = "impls")
    public void restoredStatesAreIndependentOfEachOther(String impl) {
        var f = fixture(impl);
        populate(f);
        var expected = dump(f.state);
        var snapshot = f.state.copy();

        var r1 = new Fixture(snapshot.copy(), f.ppf, f.innerA, f.innerB);
        var r2 = snapshot.copy();
        mutate(r1);

        assertEquals(dump(r2), expected);
    }

}
