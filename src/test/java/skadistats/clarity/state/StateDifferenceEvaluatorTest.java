package skadistats.clarity.state;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.model.s2.field.PolymorphicPointerField;
import skadistats.clarity.state.s2.S2EntityState;
import skadistats.clarity.util.FieldPathUtil;
import skadistats.clarity.util.StateDifferenceEvaluator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static skadistats.clarity.state.TestFields.*;

public class StateDifferenceEvaluatorTest {

    @DataProvider(name = "impls")
    public Object[][] impls() {
        return new Object[][] {
            {TestStateFactory.NESTED_ARRAY},
            {TestStateFactory.TREE_MAP},
            {TestStateFactory.FLAT},
        };
    }

    private record Diff(List<FieldPath> added, List<FieldPath> deleted, List<FieldPath> changed) {}

    private static EntityState state(String impl) {
        var root = serializer("Root", named("i", intField()), named("list", vectorFieldOf(intField())));
        return TestStateFactory.of(impl).create(rootField(root), 1);
    }

    private static void write(EntityState s, S2FieldPath fp, Object v) {
        ((S2EntityState) s).applyMutation(fp, new StateMutation.WriteValue(v));
    }

    private static void resize(EntityState s, int n) {
        ((S2EntityState) s).applyMutation(fp(1), new StateMutation.ResizeVector(n));
    }

    private static EntityState withList(String impl, int length, int... values) {
        var s = state(impl);
        write(s, fp(0), 1);
        resize(s, length);
        for (var i = 0; i < values.length; i++) {
            write(s, fp(1, i), values[i]);
        }
        return s;
    }

    private static void assertAnalyzerReplay(EntityState prev, EntityState cur) {
        var list = new ArrayList<>(leaves(prev));
        new StateDifferenceEvaluator(prev, cur) {
            @Override
            protected void onPropertiesDeleted(List<FieldPath> fieldPaths) {
                var idx = Collections.binarySearch(list, fieldPaths.get(0), FieldPathUtil::compare);
                assertTrue(idx >= 0, "deleted batch starts at a path that is not listed: " + fieldPaths);
                var run = list.subList(idx, Math.min(list.size(), idx + fieldPaths.size()));
                assertEquals(run, fieldPaths);
                run.clear();
            }
            @Override
            protected void onPropertiesAdded(List<FieldPath> fieldPaths) {
                var idx = Collections.binarySearch(list, fieldPaths.get(0), FieldPathUtil::compare);
                assertTrue(idx < 0, "added batch starts at a path that is already listed: " + fieldPaths);
                list.addAll(-idx - 1, fieldPaths);
            }
            @Override
            protected void onPropertyChanged(FieldPath fieldPath) {
            }
        }.work();
        assertEquals(list, leaves(cur));
    }

    private static Diff diff(EntityState prev, EntityState cur) {
        assertAnalyzerReplay(prev, cur);
        var added = new ArrayList<FieldPath>();
        var deleted = new ArrayList<FieldPath>();
        var changed = new ArrayList<FieldPath>();
        new StateDifferenceEvaluator(prev, cur) {
            @Override
            protected void onPropertiesDeleted(List<FieldPath> fieldPaths) {
                deleted.addAll(fieldPaths);
            }
            @Override
            protected void onPropertiesAdded(List<FieldPath> fieldPaths) {
                added.addAll(fieldPaths);
            }
            @Override
            protected void onPropertyChanged(FieldPath fieldPath) {
                changed.add(fieldPath);
            }
        }.work();
        return new Diff(added, deleted, changed);
    }

    @Test(dataProvider = "impls")
    public void identicalStatesDiffEmpty(String impl) {
        var d = diff(withList(impl, 3, 10, 20), withList(impl, 3, 10, 20));
        assertEquals(d, new Diff(List.of(), List.of(), List.of()));
    }

    @Test(dataProvider = "impls")
    public void grownVectorReportsLengthAndAddedElements(String impl) {
        var d = diff(withList(impl, 1, 10), withList(impl, 3, 10, 20, 30));
        assertEquals(d.added(), List.of(fp(1, 1), fp(1, 2)));
        assertEquals(d.deleted(), List.of());
        assertEquals(d.changed(), List.of(fp(1)));
    }

    @Test(dataProvider = "impls")
    public void shrunkVectorReportsLengthAndDeletedElements(String impl) {
        var d = diff(withList(impl, 3, 10, 20, 30), withList(impl, 1, 10));
        assertEquals(d.added(), List.of());
        assertEquals(d.deleted(), List.of(fp(1, 1), fp(1, 2)));
        assertEquals(d.changed(), List.of(fp(1)));
    }

    @Test(dataProvider = "impls")
    public void shrunkWithoutOccupiedElementsReportsOnlyLength(String impl) {
        var emptied = withList(impl, 5);
        resize(emptied, 0);
        var d = diff(withList(impl, 5), emptied);
        assertEquals(d, new Diff(List.of(), List.of(), List.of(fp(1))));
    }

    @Test(dataProvider = "impls")
    public void growFromUnsizedVectorReportsLength(String impl) {
        var unsized = state(impl);
        write(unsized, fp(0), 1);
        var d = diff(unsized, withList(impl, 2));
        assertEquals(d, new Diff(List.of(), List.of(), List.of(fp(1))));
    }

    @Test(dataProvider = "impls")
    public void equalLengthReportsOnlyChangedElements(String impl) {
        var d = diff(withList(impl, 3, 10, 20, 30), withList(impl, 3, 10, 21, 30));
        assertEquals(d, new Diff(List.of(), List.of(), List.of(fp(1, 1))));
    }

    private static EntityState withNestedVectors(String impl, int elements) {
        var element = serializer("E", named("inner", vectorFieldOf(intField())));
        var root = serializer("Root", named("elems", vectorFieldOf(serializerField(element))));
        var s = TestStateFactory.of(impl).create(rootField(root), 1);
        ((S2EntityState) s).applyMutation(fp(0), new StateMutation.ResizeVector(elements));
        for (var i = 0; i < elements; i++) {
            ((S2EntityState) s).applyMutation(fp(0, i, 0), new StateMutation.ResizeVector(2));
        }
        return s;
    }

    @Test(dataProvider = "impls")
    public void vectorsOfDroppedElementsAreNotReported(String impl) {
        var d = diff(withNestedVectors(impl, 3), withNestedVectors(impl, 1));
        assertEquals(d.added(), List.of());
        assertEquals(d.deleted(), List.of());
        assertEquals(d.changed(), List.of(fp(0)));
    }

    @Test(dataProvider = "impls")
    public void vectorsOfAddedElementsAreReportedChanged(String impl) {
        var d = diff(withNestedVectors(impl, 1), withNestedVectors(impl, 3));
        assertEquals(d.added(), List.of());
        assertEquals(d.deleted(), List.of());
        assertEquals(d.changed(), List.of(fp(0), fp(0, 1, 0), fp(0, 2, 0)));
    }

    @Test(dataProvider = "impls")
    public void vectorUnsizedInCurrentStateReportsLength(String impl) {
        var unsized = state(impl);
        write(unsized, fp(0), 1);
        var d = diff(withList(impl, 2), unsized);
        assertEquals(d, new Diff(List.of(), List.of(), List.of(fp(1))));
    }

    private static List<FieldPath> leaves(EntityState state) {
        var out = new ArrayList<FieldPath>();
        state.fieldPathIterator().forEachRemaining(out::add);
        return out;
    }

    private static void assertContiguousBatches(EntityState prev, EntityState cur) {
        var prevLeaves = leaves(prev);
        var curLeaves = leaves(cur);
        new StateDifferenceEvaluator(prev, cur) {
            @Override
            protected void onPropertiesDeleted(List<FieldPath> fieldPaths) {
                assertContiguousRun(prevLeaves, fieldPaths);
            }
            @Override
            protected void onPropertiesAdded(List<FieldPath> fieldPaths) {
                assertContiguousRun(curLeaves, fieldPaths);
            }
            @Override
            protected void onPropertyChanged(FieldPath fieldPath) {
            }
        }.work();
    }

    private static void assertContiguousRun(List<FieldPath> leaves, List<FieldPath> batch) {
        var start = leaves.indexOf(batch.get(0));
        assertTrue(start >= 0, "batch starts with a path that is not a leaf: " + batch);
        assertEquals(batch, leaves.subList(start, start + batch.size()));
    }

    @Test(dataProvider = "impls")
    public void batchesAreContiguousRunsOfLeafPaths(String impl) {
        assertContiguousBatches(withList(impl, 4, 10, 20, 30, 40), withList(impl, 1, 10));
        assertContiguousBatches(withList(impl, 1, 10), withList(impl, 4, 10, 20, 30, 40));
        assertContiguousBatches(withList(impl, 4, 10, 20, 30, 40), withList(impl, 4, 10, 21, 30, 41));
        assertContiguousBatches(withList(impl, 3, 10, 20, 30), withList(impl, 0));
        assertContiguousBatches(withNestedVectors(impl, 3), withNestedVectors(impl, 1));
        assertContiguousBatches(withNestedVectors(impl, 1), withNestedVectors(impl, 3));
    }

    private static EntityState withPointer(String impl, boolean set) {
        var inner = serializer("Inner", named("x", intField()), named("v", vectorFieldOf(intField())));
        var root = serializer("Root", named("i", intField()), named("p", pointerField(inner)));
        var s = TestStateFactory.of(impl).create(rootField(root), 1);
        write(s, fp(0), 1);
        if (set) {
            ((S2EntityState) s).applyMutation(fp(1), new StateMutation.SwitchFixedPointer(inner));
            write(s, fp(1, 0), 5);
            ((S2EntityState) s).applyMutation(fp(1, 1), new StateMutation.ResizeVector(2));
            write(s, fp(1, 1, 0), 6);
        }
        return s;
    }

    @Test(dataProvider = "impls")
    public void pointerBatchesAreContiguousRunsOfLeafPaths(String impl) {
        assertContiguousBatches(withPointer(impl, true), withPointer(impl, false));
        assertContiguousBatches(withPointer(impl, false), withPointer(impl, true));
    }

    private static PolymorphicPointerField pointer(int id, Serializer... serializers) {
        var ppf = polymorphicPointerField(serializers);
        ppf.setPointerId(id);
        return ppf;
    }

    private static void select(EntityState s, S2FieldPath fp, PolymorphicPointerField ppf, Serializer ser) {
        ((S2EntityState) s).applyMutation(fp, new StateMutation.SwitchPolymorphicPointer(ppf.getPointerId(), ser));
    }

    private static List<FieldPath> below(EntityState state, int... prefix) {
        var out = new ArrayList<FieldPath>();
        for (var leaf : leaves(state)) {
            var path = (S2FieldPath) leaf;
            var inside = path.last() >= prefix.length;
            for (var i = 0; inside && i < prefix.length; i++) inside = path.get(i) == prefix[i];
            if (inside) out.add(leaf);
        }
        return out;
    }

    private static void assertSwitchDiff(EntityState prev, EntityState cur, int[] prefix, List<FieldPath> changed) {
        var d = diff(prev, cur);
        assertEquals(d.deleted(), below(prev, prefix));
        assertEquals(d.added(), below(cur, prefix));
        assertEquals(d.changed(), changed);
        assertContiguousBatches(prev, cur);
    }

    private static final class Switchable {
        private final PolymorphicPointerField ptr;
        private final Serializer a;
        private final Serializer b;
        private final Serializer root;

        private Switchable(Serializer a, Serializer b) {
            this.a = a;
            this.b = b;
            this.ptr = pointer(0, a, b);
            this.root = serializer("Root", named("i", intField()), named("p", ptr), named("t", intField()), named("tv", vectorFieldOf(intField())));
        }

        private EntityState state(String impl, int i, Serializer selected, Consumer<EntityState> fill) {
            var s = TestStateFactory.of(impl).create(rootField(root), 4);
            write(s, fp(0), i);
            write(s, fp(2), 7);
            if (selected != null) {
                select(s, fp(1), ptr, selected);
                fill.accept(s);
            }
            return s;
        }
    }

    private static final Consumer<EntityState> NOTHING = s -> {};

    @Test(dataProvider = "impls")
    public void switchedPointerWithSameLeafCountReportsDeletedAndAdded(String impl) {
        var f = new Switchable(
            serializer("A", named("x", intField()), named("y", intField())),
            serializer("B", named("p", intField()), named("q", intField())));
        var prev = f.state(impl, 1, f.a, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 1), 2); });
        var cur = f.state(impl, 2, f.b, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 1), 3); });
        assertSwitchDiff(prev, cur, new int[] {1}, List.of(fp(0)));
        assertEquals(diff(prev, cur).deleted(), List.of(fp(1, 0), fp(1, 1)));
    }

    @Test(dataProvider = "impls")
    public void switchedPointerWithDifferentLeafCounts(String impl) {
        var f = new Switchable(
            serializer("A", named("x", intField())),
            serializer("B", named("p", intField()), named("q", intField()), named("r", intField())));
        var one = f.state(impl, 1, f.a, s -> write(s, fp(1, 0), 1));
        var three = f.state(impl, 1, f.b, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 1), 2); write(s, fp(1, 2), 3); });
        assertSwitchDiff(one, three, new int[] {1}, List.of());
        assertSwitchDiff(three, one, new int[] {1}, List.of());
    }

    @Test(dataProvider = "impls")
    public void switchedPointerVectorsReportCurrentLengthAgainstEmpty(String impl) {
        var f = new Switchable(
            serializer("A", named("x", intField()), named("v", vectorFieldOf(intField()))),
            serializer("B", named("y", intField()), named("v", vectorFieldOf(intField()))));
        Consumer<EntityState> three = s -> {
            resizeAt(s, fp(1, 1), 3);
            write(s, fp(1, 1, 0), 7);
            write(s, fp(1, 1, 2), 9);
        };
        Consumer<EntityState> two = s -> {
            resizeAt(s, fp(1, 1), 2);
            write(s, fp(1, 1, 1), 8);
        };
        Consumer<EntityState> empty = s -> resizeAt(s, fp(1, 1), 0);
        var prev = f.state(impl, 1, f.a, three);
        assertSwitchDiff(prev, f.state(impl, 1, f.b, two), new int[] {1}, List.of(fp(1, 1)));
        assertSwitchDiff(prev, f.state(impl, 1, f.b, empty), new int[] {1}, List.of());
        assertSwitchDiff(prev, f.state(impl, 1, f.b, NOTHING), new int[] {1}, List.of());
    }

    @Test(dataProvider = "impls")
    public void vectorOnlyInOneSerializer(String impl) {
        var f = new Switchable(
            serializer("A", named("v", vectorFieldOf(intField()))),
            serializer("B", named("x", intField())));
        var withVector = f.state(impl, 1, f.a, s -> resizeAt(s, fp(1, 0), 2));
        var withLeaf = f.state(impl, 1, f.b, s -> write(s, fp(1, 0), 5));
        assertSwitchDiff(withVector, withLeaf, new int[] {1}, List.of());
        assertSwitchDiff(withLeaf, withVector, new int[] {1}, List.of(fp(1, 0)));
    }

    @Test(dataProvider = "impls")
    public void pointerSetAndUnset(String impl) {
        var f = new Switchable(
            serializer("A", named("x", intField()), named("v", vectorFieldOf(intField()))),
            serializer("B", named("y", intField())));
        Consumer<EntityState> fill = s -> {
            write(s, fp(1, 0), 4);
            resizeAt(s, fp(1, 1), 2);
            write(s, fp(1, 1, 0), 6);
        };
        var set = f.state(impl, 1, f.a, fill);
        var unset = f.state(impl, 1, null, NOTHING);
        assertSwitchDiff(set, unset, new int[] {1}, List.of());
        assertSwitchDiff(unset, set, new int[] {1}, List.of(fp(1, 1)));
    }

    @Test(dataProvider = "impls")
    public void equalOuterPointerWithSwitchedInnerPointer(String impl) {
        var innerA = serializer("IA", named("x", intField()), named("v", vectorFieldOf(intField())));
        var innerB = serializer("IB", named("y", intField()), named("z", intField()));
        var inner = pointer(1, innerA, innerB);
        var mid = serializer("Mid", named("m", intField()), named("inner", inner));
        var other = serializer("Other", named("o", intField()));
        var outer = pointer(0, mid, other);
        var root = serializer("Root", named("i", intField()), named("outer", outer));

        Function<Object[], EntityState> build = args -> {
            var s = TestStateFactory.of(impl).create(rootField(root), 4);
            write(s, fp(0), 1);
            select(s, fp(1), outer, mid);
            write(s, fp(1, 0), (Integer) args[0]);
            select(s, fp(1, 1), inner, (Serializer) args[1]);
            return s;
        };
        var prev = build.apply(new Object[] {1, innerA});
        write(prev, fp(1, 1, 0), 3);
        resizeAt(prev, fp(1, 1, 1), 2);
        write(prev, fp(1, 1, 1, 1), 4);
        var cur = build.apply(new Object[] {2, innerB});
        write(cur, fp(1, 1, 0), 3);
        write(cur, fp(1, 1, 1), 5);
        assertSwitchDiff(prev, cur, new int[] {1, 1}, List.of(fp(1, 0)));

        var d = diff(prev, cur);
        assertEquals(d.deleted(), List.of(fp(1, 1, 0), fp(1, 1, 1, 1)));
        assertEquals(d.added(), List.of(fp(1, 1, 0), fp(1, 1, 1)));
    }

    @Test(dataProvider = "impls")
    public void comparableFieldsAfterSwitchedPointerAreStillDiffed(String impl) {
        var f = new Switchable(
            serializer("A", named("x", intField())),
            serializer("B", named("y", intField()), named("z", intField())));
        var prev = f.state(impl, 1, f.a, s -> write(s, fp(1, 0), 1));
        var cur = f.state(impl, 1, f.b, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 1), 2); });
        write(cur, fp(2), 8);
        resizeAt(prev, fp(3), 1);
        write(prev, fp(3, 0), 5);
        resizeAt(cur, fp(3), 2);
        write(cur, fp(3, 0), 5);
        write(cur, fp(3, 1), 6);
        var d = diff(prev, cur);
        assertEquals(d.deleted(), List.of(fp(1, 0)));
        assertEquals(d.added(), List.of(fp(1, 0), fp(1, 1), fp(3, 1)));
        assertEquals(d.changed(), List.of(fp(2), fp(3)));
        assertContiguousBatches(prev, cur);
    }

    @Test(dataProvider = "impls")
    public void gapInsideSwitchedRegion(String impl) {
        var f = new Switchable(
            serializer("A", named("a", intField()), named("b", intField()), named("c", intField())),
            serializer("B", named("a", intField()), named("b", intField()), named("c", intField())));
        var prev = f.state(impl, 1, f.a, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 2), 3); });
        var cur = f.state(impl, 1, f.b, s -> { write(s, fp(1, 0), 1); write(s, fp(1, 1), 2); write(s, fp(1, 2), 3); });
        assertSwitchDiff(prev, cur, new int[] {1}, List.of());
        var d = diff(cur, prev);
        assertEquals(d.deleted(), List.of(fp(1, 0), fp(1, 1), fp(1, 2)));
        assertEquals(d.added(), List.of(fp(1, 0), fp(1, 2)));
    }

    private static final class Adjacent {
        private final Serializer a = serializer("A", named("x", intField()), named("y", intField()));
        private final Serializer b = serializer("B", named("x", intField()));
        private final Serializer c = serializer("C", named("x", intField()));
        private final Serializer d = serializer("D", named("x", intField()), named("y", intField()), named("z", intField()));
        private final PolymorphicPointerField p1 = pointer(0, a, b);
        private final PolymorphicPointerField p2 = pointer(1, c, d);
        private final Serializer root = serializer("Root", named("p1", p1), named("p2", p2), named("t", intField()));

        private EntityState state(String impl, Serializer first, Serializer second, int value) {
            var s = TestStateFactory.of(impl).create(rootField(root), 4);
            select(s, fp(0), p1, first);
            select(s, fp(1), p2, second);
            for (var i = 0; i < first.getFieldCount(); i++) write(s, fp(0, i), value);
            for (var i = 0; i < second.getFieldCount(); i++) write(s, fp(1, i), value);
            write(s, fp(2), value);
            return s;
        }
    }

    @Test(dataProvider = "impls")
    public void adjacentSwitchedPointers(String impl) {
        var f = new Adjacent();
        var prev = f.state(impl, f.a, f.c, 1);
        var bothSwitched = f.state(impl, f.b, f.d, 2);
        var d = diff(prev, bothSwitched);
        assertEquals(d.deleted(), List.of(fp(0, 0), fp(0, 1), fp(1, 0)));
        assertEquals(d.added(), List.of(fp(0, 0), fp(1, 0), fp(1, 1), fp(1, 2)));
        assertEquals(d.changed(), List.of(fp(2)));
        assertContiguousBatches(prev, bothSwitched);

        var onlySecond = f.state(impl, f.a, f.d, 2);
        var e = diff(prev, onlySecond);
        assertEquals(e.deleted(), List.of(fp(1, 0)));
        assertEquals(e.added(), List.of(fp(1, 0), fp(1, 1), fp(1, 2)));
        assertEquals(e.changed(), List.of(fp(0, 0), fp(0, 1), fp(2)));
    }

    private static void resizeAt(EntityState s, S2FieldPath fp, int n) {
        ((S2EntityState) s).applyMutation(fp, new StateMutation.ResizeVector(n));
    }

}
