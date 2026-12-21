package skadistats.clarity.processor.modifiers;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.event.Insert;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.reader.OnReset;
import skadistats.clarity.processor.reader.OnTickStart;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.ControllableRunner;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.wire.shared.demo.proto.Demo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

public class ModifiersSeekTest {

    private static final int SNAPSHOT_INTERVAL = 1800;
    private static final int[] DOTA_TARGETS = {20000, 6000, 6010, 100, 12000, 30, 0};
    private static final int[] DEADLOCK_TARGETS = {30000, 10000, 10010, 200, 20000, 30, 0};

    @DataProvider
    public Object[][] cases() {
        var cases = new ArrayList<Object[]>();
        for (var snapshot : new boolean[]{false, true}) {
            cases.add(new Object[]{ModifiersTest.Format.DOTA, "dota/s2/normal/1560289528.dem", DOTA_TARGETS, snapshot});
            cases.add(new Object[]{ModifiersTest.Format.DEADLOCK, "deadlock/newer/19206063.dem", DEADLOCK_TARGETS, snapshot});
        }
        return cases.toArray(new Object[0][]);
    }

    public static class Mirror {
        @Insert
        Modifiers modifiers;
        @Insert
        StringTables tables;

        final ModifiersTest.Format format;
        final Map<Integer, Modifier> mirror = new HashMap<>();
        final List<String> failures = new ArrayList<>();
        final List<String> seekEvents = new ArrayList<>();
        Map<Integer, Modifier> beforeSeek;
        boolean recording;
        boolean completed;
        int resets;

        Mirror(ModifiersTest.Format format) {
            this.format = format;
        }

        @OnReset
        public void onReset(Demo.CDemoStringTables packet, ResetPhase phase) {
            if (phase == ResetPhase.START) {
                resets++;
                beforeSeek = new HashMap<>(mirror);
                seekEvents.clear();
                recording = true;
                completed = false;
            } else if (phase == ResetPhase.COMPLETE) {
                completed = true;
            }
        }

        @OnTickStart
        public void onTickStart(Context ctx, boolean synthetic) {
            if (completed) {
                recording = false;
                completed = false;
            }
        }

        @OnModifierAdded
        public void onAdded(Modifier modifier) {
            log("A", modifier);
            checkName(modifier);
            if (mirror.put(modifier.getSerial(), modifier) != null) {
                failures.add("added twice " + modifier);
            }
        }

        @OnModifierChanged
        public void onChanged(Modifier previous, Modifier current) {
            log("C", current);
            checkName(previous);
            checkName(current);
            var seen = mirror.put(current.getSerial(), current);
            if (seen == null || ModifiersTest.differsOutsideRenewal(format, seen, previous)) {
                failures.add("changed from unknown " + previous);
            }
            if (!ModifiersTest.differsOutsideRenewal(format, previous, current)) {
                failures.add("changed on renewal only " + current);
            }
        }

        @OnModifierRenewed
        public void onRenewed(Modifier previous, Modifier current) {
            log("N", current);
            var seen = mirror.put(current.getSerial(), current);
            if (seen == null || ModifiersTest.differsOutsideRenewal(format, seen, previous)) {
                failures.add("renewed from unknown " + previous);
            }
            if (ModifiersTest.differsOutsideRenewal(format, previous, current)) {
                failures.add("renewed with other change " + current);
            }
            if (Float.floatToRawIntBits(previous.getLastAppliedTime()) == Float.floatToRawIntBits(current.getLastAppliedTime())) {
                failures.add("renewed without new time " + current);
            }
        }

        @OnModifierRemoved
        public void onRemoved(Modifier modifier) {
            log("R", modifier);
            checkName(modifier);
            if (mirror.remove(modifier.getSerial()) == null) {
                failures.add("removed unknown " + modifier);
            }
        }

        private void checkName(Modifier modifier) {
            if (recording && format == ModifiersTest.Format.DOTA && modifier.getName() == null) {
                failures.add("no name in seek event " + modifier);
            }
        }

        private void log(String kind, Modifier modifier) {
            if (recording) {
                seekEvents.add(kind + modifier.getSerial());
            }
        }
    }

    public static class LinearStates {
        @Insert
        Modifiers modifiers;

        final List<Integer> pending = new ArrayList<>();
        final Map<Integer, Map<Integer, Modifier>> states = new HashMap<>();

        @UsesModifiers
        @OnTickStart
        public void onTickStart(Context ctx, boolean synthetic) {
            for (var it = pending.iterator(); it.hasNext(); ) {
                var target = it.next();
                if (ctx.getTick() > target) {
                    states.put(target, new HashMap<>(snapshotOf(modifiers)));
                    it.remove();
                }
            }
        }
    }

    private static Map<Integer, Modifier> snapshotOf(Modifiers modifiers) {
        var map = new HashMap<Integer, Modifier>();
        for (var m : modifiers.getAll()) {
            map.put(m.getSerial(), m);
        }
        return map;
    }

    private static void assertSeekEvents(ModifiersTest.Format format, List<String> events, Map<Integer, Modifier> before, Map<Integer, Modifier> after, String message) {
        var removed = new TreeSet<Integer>();
        var changed = new TreeSet<Integer>();
        var renewed = new TreeSet<Integer>();
        var added = new TreeSet<Integer>();
        var lastRank = 0;
        for (var event : events) {
            var kind = event.charAt(0);
            var rank = "RCNA".indexOf(kind);
            assertTrue(rank >= lastRank, message + " event order " + events);
            lastRank = rank;
            var serial = Integer.parseInt(event.substring(1));
            var target = kind == 'R' ? removed : kind == 'C' ? changed : kind == 'N' ? renewed : added;
            assertTrue(target.add(serial), message + " serial raised twice " + event);
        }
        var expectedRemoved = new TreeSet<>(before.keySet());
        expectedRemoved.removeAll(after.keySet());
        var expectedAdded = new TreeSet<>(after.keySet());
        expectedAdded.removeAll(before.keySet());
        var expectedChanged = new TreeSet<Integer>();
        var expectedRenewed = new TreeSet<Integer>();
        for (var m : after.values()) {
            var old = before.get(m.getSerial());
            if (old == null) {
                continue;
            }
            if (ModifiersTest.differsOutsideRenewal(format, old, m)) {
                expectedChanged.add(m.getSerial());
            } else if (Float.floatToRawIntBits(old.getLastAppliedTime()) != Float.floatToRawIntBits(m.getLastAppliedTime())) {
                expectedRenewed.add(m.getSerial());
            }
        }
        assertEquals(removed, expectedRemoved, message + " removed by seek");
        assertEquals(changed, expectedChanged, message + " changed by seek");
        assertEquals(renewed, expectedRenewed, message + " renewed by seek");
        assertEquals(added, expectedAdded, message + " added by seek");
    }

    private static void assertMatchesTable(ModifiersTest.Format format, Modifiers modifiers, StringTable table, String message) {
        var expected = new TreeMap<Integer, Integer>();
        for (var i = 0; i < table.getEntryCount(); i++) {
            var value = table.getValueByIndex(i);
            if (value == null || value.isEmpty()) {
                continue;
            }
            var parsed = format.parse(value.toByteArray());
            if (format.active.test(parsed)) {
                expected.put(format.serial.applyAsInt(parsed), i);
            }
        }
        var actual = new TreeMap<Integer, Integer>();
        for (var m : modifiers.getAll()) {
            actual.put(m.getSerial(), m.getSlot());
            assertEquals(m.getBytes(), table.getValueByIndex(m.getSlot()).toByteArray(), message + " bytes " + m);
            assertEquals(modifiers.getByParent(m.getParent()).stream().filter(x -> x == m).count(), 1L, message + " parent index " + m);
            assertEquals(modifiers.getBySerial(m.getSerial()), m, message);
            if (format == ModifiersTest.Format.DOTA) {
                assertNotNull(m.getName(), message + " name " + m);
            }
        }
        assertEquals(actual, expected, message + " table scan");
        var parentCounts = new HashMap<Integer, Integer>();
        for (var m : modifiers.getAll()) {
            parentCounts.merge(m.getParent(), 1, Integer::sum);
        }
        parentCounts.forEach((handle, count) -> assertEquals(modifiers.getByParent(handle).size(), (int) count, message + " parent size " + handle));
    }

    @Test(dataProvider = "cases", timeOut = 600_000)
    public void stateFollowsSeeks(ModifiersTest.Format format, String name, int[] targets, boolean snapshot) throws Exception {
        var path = ModifiersTest.replay(name).toString();
        var linear = new LinearStates();
        if (snapshot) {
            for (var target : targets) {
                linear.pending.add(target);
            }
            try (var source = new MappedFileSource(path)) {
                new SimpleRunner(source).runWith(linear);
            }
        }
        try (var source = new MappedFileSource(path)) {
            var checker = new Mirror(format);
            var runner = new ControllableRunner(source);
            if (snapshot) {
                runner.withSnapshotSeek(SNAPSHOT_INTERVAL);
            }
            runner.runWith(checker);
            var sizes = new ArrayList<Integer>();
            for (var target : targets) {
                runner.seek(target);
                var message = (snapshot ? "snapshot" : "full packet") + " seek(" + target + ")";
                var table = checker.tables.forName("ActiveModifiers");
                assertNotNull(table);
                assertMatchesTable(format, checker.modifiers, table, message);
                var current = snapshotOf(checker.modifiers);
                assertSeekEvents(format, checker.seekEvents, checker.beforeSeek, current, message);
                assertEquals(checker.mirror.keySet(), current.keySet(), message + " mirror");
                for (var m : current.values()) {
                    var mirrored = checker.mirror.get(m.getSerial());
                    assertSame(mirrored, checker.modifiers.getBySerial(m.getSerial()), message + " mirror instance " + m);
                    assertFalse(ModifiersTest.differsOutsideRenewal(format, mirrored, m), message + " mirror " + m);
                    assertEquals(Float.floatToRawIntBits(mirrored.getLastAppliedTime()), Float.floatToRawIntBits(m.getLastAppliedTime()), message + " mirror renewal " + m);
                    assertEquals(mirrored.getBytes(), m.getBytes(), message + " mirror bytes " + m);
                }
                if (snapshot) {
                    var reference = linear.states.get(target);
                    assertEquals(current.keySet(), reference.keySet(), message + " linear");
                    for (var m : current.values()) {
                        assertEquals(m.getBytes(), reference.get(m.getSerial()).getBytes(), message + " linear " + m);
                        assertEquals(m.getSlot(), reference.get(m.getSerial()).getSlot(), message + " linear slot " + m);
                    }
                }
                sizes.add(current.size());
            }
            System.out.printf("modifier seeks %s snapshot=%b sizes=%s resets=%d%n", name, snapshot, sizes, checker.resets);
            assertTrue(checker.failures.isEmpty(), checker.failures.toString());
            assertEquals(checker.resets, targets.length);
            assertTrue(sizes.stream().distinct().count() > 3, "sizes " + sizes);
            runner.halt();
            runner.join();
        }
    }
}
