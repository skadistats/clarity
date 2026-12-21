package skadistats.clarity.processor.runner;

import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.event.Insert;
import skadistats.clarity.model.CombatLogEntry;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.processor.gameevents.OnCombatLogEntry;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.reader.OnTickEnd;
import skadistats.clarity.processor.stringtables.OnStringTableEntry;
import skadistats.clarity.processor.stringtables.OnStringTableTruncated;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.source.MappedFileSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class ControllableRunnerSeekEventsTest {

    private static final String REPLAY_DIR =
            System.getProperty("clarity.test.replayDir", System.getProperty("user.home") + "/projects/clarity/replays");
    private static final String REPLAY = "dota/s2/normal/1560289528.dem";
    private static final int SNAPSHOT_INTERVAL = 1800;

    private static Path replay() {
        var replay = Paths.get(REPLAY_DIR, REPLAY);
        if (!Files.isReadable(replay)) {
            throw new SkipException("replay not available: " + replay);
        }
        return replay;
    }

    @DataProvider(name = "seekModes")
    public Object[][] seekModes() {
        return new Object[][]{{false}, {true}};
    }

    private static ControllableRunner newRunner(MappedFileSource source, boolean snapshot) throws java.io.IOException {
        var runner = new ControllableRunner(source);
        if (snapshot) {
            runner.withSnapshotSeek(SNAPSHOT_INTERVAL);
        }
        return runner;
    }

    public static class TickEndCounter {
        final Map<Integer, Integer> ends = new TreeMap<>();

        @OnTickEnd
        public void onTickEnd(Context ctx, boolean synthetic) {
            synchronized (ends) {
                ends.merge(ctx.getTick(), 1, Integer::sum);
            }
        }

        int count(int tick) {
            synchronized (ends) {
                return ends.getOrDefault(tick, 0);
            }
        }

        int maxCount() {
            synchronized (ends) {
                return ends.values().stream().mapToInt(Integer::intValue).max().orElse(0);
            }
        }
    }

    public static class CombatLogCounter {
        final Map<Integer, Integer> counts = new TreeMap<>();

        @OnCombatLogEntry
        public void onCombatLogEntry(Context ctx, CombatLogEntry entry) {
            synchronized (counts) {
                counts.merge(ctx.getTick(), 1, Integer::sum);
            }
        }

        int count(int tick) {
            synchronized (counts) {
                return counts.getOrDefault(tick, 0);
            }
        }

        int total() {
            synchronized (counts) {
                return counts.values().stream().mapToInt(Integer::intValue).sum();
            }
        }

        void clear() {
            synchronized (counts) {
                counts.clear();
            }
        }
    }

    public static class StringTableMirror {
        static final String TABLE = "ActiveModifiers";

        @Insert
        StringTables tables;

        final List<String> keys = new ArrayList<>();
        final List<Object> values = new ArrayList<>();

        @OnStringTableEntry(TABLE)
        public void onEntry(StringTable table, int index, String key, ByteString value) {
            while (keys.size() <= index) {
                keys.add(null);
                values.add(null);
            }
            keys.set(index, key);
            values.set(index, value);
        }

        @OnStringTableTruncated(TABLE)
        public void onTruncated(StringTable table, int entryCount) {
            keys.subList(entryCount, keys.size()).clear();
            values.subList(entryCount, values.size()).clear();
        }
    }

    private static void assertMirrorMatches(StringTableMirror mirror, StringTable table, String message) {
        assertEquals(mirror.keys.size(), table.getEntryCount(), message + " count");
        for (var i = 0; i < table.getEntryCount(); i++) {
            assertEquals(mirror.keys.get(i), table.getNameByIndex(i), message + " key " + i);
            assertEquals(mirror.values.get(i), table.getValueByIndex(i), message + " value " + i);
        }
    }

    @Test(dataProvider = "seekModes", timeOut = 180_000)
    public void stringTableMirrorFollowsBackwardSeeks(boolean snapshot) throws Exception {
        try (var source = new MappedFileSource(replay().toString())) {
            var mirror = new StringTableMirror();
            var runner = newRunner(source, snapshot).runWith(mirror);
            var sizes = new HashSet<Integer>();
            for (var target : new int[]{20000, 6000, 6010, 100, 12000, 30, 0}) {
                runner.seek(target);
                var table = mirror.tables.forName(StringTableMirror.TABLE);
                assertMirrorMatches(mirror, table, "seek(" + target + ")");
                sizes.add(table.getEntryCount());
            }
            assertTrue(sizes.size() > 3, "table sizes: " + sizes);
            runner.halt();
            runner.join();
        }
    }

    @Test(dataProvider = "seekModes", timeOut = 120_000)
    public void tickEndOncePerTickAfterRunWithAndSeek(boolean snapshot) throws Exception {
        var path = replay().toString();
        for (var target : new int[]{0, 1, 2, 5, 6, 3000}) {
            try (var source = new MappedFileSource(path)) {
                var counter = new TickEndCounter();
                var runner = newRunner(source, snapshot).runWith(counter);
                runner.seek(target);
                assertEquals(runner.getTick(), target);
                if (target <= 5) {
                    for (var t = 0; t <= target; t++) {
                        assertEquals(counter.count(t), 1, "seek(" + target + ") tick " + t);
                    }
                } else {
                    assertEquals(counter.count(0), 1, "seek(" + target + ") tick 0");
                    assertEquals(counter.count(target), 1, "seek(" + target + ") target tick");
                }
                assertEquals(counter.maxCount(), 1, "seek(" + target + ")");
                runner.seek(target);
                assertEquals(runner.getTick(), target);
                assertEquals(counter.count(target), 1, "repeated seek(" + target + ")");
                assertEquals(counter.maxCount(), 1, "repeated seek(" + target + ")");
                runner.halt();
                runner.join();
            }
        }
    }

    @Test(dataProvider = "seekModes", timeOut = 120_000)
    public void tickEndOncePerTickAfterSmallSeeks(boolean snapshot) throws Exception {
        try (var source = new MappedFileSource(replay().toString())) {
            var counter = new TickEndCounter();
            var runner = newRunner(source, snapshot).runWith(counter);
            runner.seek(1000);
            var cur = runner.getTick();
            assertEquals(counter.count(cur), 1);
            var mustHaveEnd = new HashSet<Integer>();
            for (var round = 0; round < 3; round++) {
                for (var d = 1; d <= 5; d++) {
                    var from = cur;
                    cur += d;
                    runner.seek(cur);
                    assertEquals(runner.getTick(), cur);
                    for (var t = from + 1; t <= cur; t++) mustHaveEnd.add(t);
                }
                runner.seek(cur);
                assertEquals(runner.getTick(), cur);
                for (var i = 0; i < 3; i++) {
                    runner.tick();
                    cur++;
                    assertEquals(runner.getTick(), cur);
                    mustHaveEnd.add(cur);
                }
                cur += 6;
                runner.seek(cur);
                assertEquals(runner.getTick(), cur);
                mustHaveEnd.add(cur);
            }
            runner.halt();
            runner.join();
            assertTrue(mustHaveEnd.size() > 40);
            for (var t : mustHaveEnd) {
                assertEquals(counter.count(t), 1, "tick " + t);
            }
            assertEquals(counter.maxCount(), 1);
        }
    }

    @Test(dataProvider = "seekModes", timeOut = 180_000)
    public void combatLogRaisedOnlyByTicksAfterSeek(boolean snapshot) throws Exception {
        var path = replay().toString();
        var linear = new CombatLogCounter();
        try (var source = new MappedFileSource(path)) {
            new SimpleRunner(source).runWith(linear);
        }
        var candidates = new ArrayList<Integer>();
        synchronized (linear.counts) {
            for (var tick : linear.counts.keySet()) {
                if (tick > 3000 && linear.count(tick + 1) + linear.count(tick + 2) + linear.count(tick + 3) > 0) {
                    candidates.add(tick);
                }
            }
        }
        assertTrue(candidates.size() > 20, "candidates: " + candidates.size());
        var targets = new int[]{
                candidates.get(candidates.size() / 2),
                candidates.get(candidates.size() - 5),
                candidates.get(10),
                candidates.get(candidates.size() / 4)
        };

        try (var source = new MappedFileSource(path)) {
            var counter = new CombatLogCounter();
            var runner = newRunner(source, snapshot).runWith(counter);
            var nonTrivial = 0;
            for (var target : targets) {
                counter.clear();
                runner.seek(target);
                assertEquals(runner.getTick(), target);
                assertEquals(counter.total(), 0, "seek(" + target + ") must raise no combat log entries");
                var expected = 0;
                for (var i = 1; i <= 3; i++) {
                    runner.tick();
                    assertEquals(runner.getTick(), target + i);
                    assertEquals(counter.count(target + i), linear.count(target + i), "tick " + (target + i));
                    expected += linear.count(target + i);
                }
                assertEquals(counter.total(), expected);
                nonTrivial += expected;
            }
            assertTrue(nonTrivial > 0);
            runner.halt();
            runner.join();
        }
    }

    @Test(dataProvider = "seekModes", timeOut = 60_000)
    public void negativeSeekTargetThrows(boolean snapshot) throws Exception {
        try (var source = new MappedFileSource(replay().toString())) {
            var runner = newRunner(source, snapshot).runWith(new Object());
            expectThrows(IllegalArgumentException.class, () -> runner.seek(-1));
            runner.halt();
            runner.join();
        }
    }
}
