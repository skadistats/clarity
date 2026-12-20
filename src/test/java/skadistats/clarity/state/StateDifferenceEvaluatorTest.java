package skadistats.clarity.state;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.state.s2.S2EntityState;
import skadistats.clarity.util.StateDifferenceEvaluator;

import java.util.ArrayList;
import java.util.List;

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

    private static Diff diff(EntityState prev, EntityState cur) {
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

}
