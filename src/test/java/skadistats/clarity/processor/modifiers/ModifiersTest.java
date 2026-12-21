package skadistats.clarity.processor.modifiers;

import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;
import skadistats.clarity.ClarityException;
import skadistats.clarity.event.Insert;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.stringtables.OnStringTableEntry;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.protobuf.GeneratedMessage;
import skadistats.clarity.wire.deadlock.proto.BaseModifier;
import skadistats.clarity.processor.reader.OnTickStart;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.wire.dota.common.proto.DOTAModifiers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.function.ToDoubleFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class ModifiersTest {

    private static final String REPLAY_DIR =
            System.getProperty("clarity.test.replayDir", System.getProperty("user.home") + "/projects/clarity/replays");
    private static final String DOTA_REPLAY = "dota/s2/normal/1560289528.dem";
    private static final String CS2_REPLAY = "cs2/350";
    private static final int CHECK_INTERVAL = 1000;

    private static final String DEADLOCK_NEWER = "deadlock/newer/19206063.dem";

    enum Format {
        DOTA(8,
                bytes -> DOTAModifiers.CDOTAModifierBuffTableEntry.parseFrom(bytes),
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).getEntryType() == DOTAModifiers.DOTA_MODIFIER_ENTRY_TYPE.DOTA_MODIFIER_ENTRY_TYPE_ACTIVE,
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).getSerialNum(),
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).getParent(),
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).getCreationTime(),
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).hasCreationTime(),
                m -> ((DOTAModifiers.CDOTAModifierBuffTableEntry) m).toBuilder().clearCreationTime().build()),
        DEADLOCK(7,
                bytes -> BaseModifier.CModifierTableEntry.parseFrom(bytes),
                m -> ((BaseModifier.CModifierTableEntry) m).getEntryType() == BaseModifier.MODIFIER_ENTRY_TYPE.MODIFIER_ENTRY_TYPE_ACTIVE,
                m -> ((BaseModifier.CModifierTableEntry) m).getSerialNumber(),
                m -> ((BaseModifier.CModifierTableEntry) m).getParent(),
                m -> ((BaseModifier.CModifierTableEntry) m).getLastAppliedTime(),
                m -> ((BaseModifier.CModifierTableEntry) m).hasLastAppliedTime(),
                m -> ((BaseModifier.CModifierTableEntry) m).toBuilder().clearLastAppliedTime().build());

        interface Parser {
            GeneratedMessage parse(byte[] bytes) throws Exception;
        }

        final int renewalField;
        final Parser parser;
        final Predicate<GeneratedMessage> active;
        final ToIntFunction<GeneratedMessage> serial;
        final ToIntFunction<GeneratedMessage> parent;
        final ToDoubleFunction<GeneratedMessage> renewal;
        final Predicate<GeneratedMessage> hasRenewal;
        final UnaryOperator<GeneratedMessage> withoutRenewal;

        Format(int renewalField, Parser parser, Predicate<GeneratedMessage> active, ToIntFunction<GeneratedMessage> serial,
               ToIntFunction<GeneratedMessage> parent, ToDoubleFunction<GeneratedMessage> renewal,
               Predicate<GeneratedMessage> hasRenewal, UnaryOperator<GeneratedMessage> withoutRenewal) {
            this.renewalField = renewalField;
            this.parser = parser;
            this.active = active;
            this.serial = serial;
            this.parent = parent;
            this.renewal = renewal;
            this.hasRenewal = hasRenewal;
            this.withoutRenewal = withoutRenewal;
        }

        GeneratedMessage parse(byte[] bytes) {
            try {
                return parser.parse(bytes);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    static boolean differsOutsideRenewal(Format format, Modifier a, Modifier b) {
        return a.getSlot() != b.getSlot()
                || a.getSerial() != b.getSerial()
                || !format.withoutRenewal.apply(a.getMessage()).equals(format.withoutRenewal.apply(b.getMessage()));
    }

    static Path replay(String name) {
        var replay = Paths.get(REPLAY_DIR, name);
        if (!Files.isReadable(replay)) {
            throw new SkipException("replay not available: " + replay);
        }
        return replay;
    }

    public static class StateChecker {
        @Insert
        Modifiers modifiers;
        @Insert
        StringTables tables;

        final Format format;
        final Map<Integer, Modifier> mirror = new HashMap<>();
        final List<String> failures = new ArrayList<>();
        int added, changed, renewed, removed, checks, maxActive, named;

        StateChecker(Format format) {
            this.format = format;
        }

        @OnModifierAdded
        public void onAdded(Modifier modifier) {
            added++;
            if (modifier.getName() != null) {
                named++;
            }
            if (mirror.values().stream().anyMatch(m -> m.getSlot() == modifier.getSlot())) {
                failures.add("added before removal of slot occupant " + modifier);
            }
            if (mirror.put(modifier.getSerial(), modifier) != null) {
                failures.add("added twice " + modifier);
            }
        }

        @OnModifierChanged
        public void onChanged(Modifier previous, Modifier current) {
            changed++;
            var seen = mirror.put(current.getSerial(), current);
            if (seen == null || differsOutsideRenewal(format, seen, previous)) {
                failures.add("changed from unknown " + previous);
            }
            if (!differsOutsideRenewal(format, previous, current)) {
                failures.add("changed on renewal only " + current);
            }
        }

        @OnModifierRenewed
        public void onRenewed(Modifier previous, Modifier current) {
            renewed++;
            var seen = mirror.put(current.getSerial(), current);
            if (seen == null || seen.getSlot() != previous.getSlot() || differsOutsideRenewal(format, seen, previous)) {
                failures.add("renewed from unknown " + previous);
            }
            if (differsOutsideRenewal(format, previous, current)) {
                failures.add("renewed with other change " + current);
            }
            if (Float.floatToRawIntBits(previous.getLastAppliedTime()) == Float.floatToRawIntBits(current.getLastAppliedTime())) {
                failures.add("renewed without new time " + current);
            }
        }

        @OnModifierRemoved
        public void onRemoved(Modifier modifier) {
            removed++;
            var seen = mirror.remove(modifier.getSerial());
            if (seen == null || differsOutsideRenewal(format, seen, modifier)) {
                failures.add("removed unknown " + modifier);
            }
        }

        @OnTickStart
        public void onTickStart(Context ctx, boolean synthetic) {
            if (ctx.getTick() % CHECK_INTERVAL != 0 || ctx.getTick() == 0) {
                return;
            }
            checks++;
            var table = tables.forName("ActiveModifiers");
            var expected = new HashMap<Integer, Modifier>();
            for (var i = 0; i < table.getEntryCount(); i++) {
                var value = table.getValueByIndex(i);
                if (value == null || value.isEmpty()) {
                    continue;
                }
                var message = format.parse(value.toByteArray());
                if (format.active.test(message)) {
                    var serial = format.serial.applyAsInt(message);
                    var actual = modifiers.getBySerial(serial);
                    if (actual == null) {
                        failures.add("tick " + ctx.getTick() + " missing serial " + serial);
                        continue;
                    }
                    assertEquals(actual.getSlot(), i);
                    assertEquals(actual.getMessage(), message);
                    assertEquals(actual.getBytes(), value.toByteArray());
                    assertEquals(actual.getParent(), format.parent.applyAsInt(message));
                    assertEquals(actual.getLastAppliedTime(), (float) format.renewal.applyAsDouble(message));
                    expected.put(actual.getSerial(), actual);
                }
            }
            assertEquals(modifiers.getAll().size(), expected.size(), "tick " + ctx.getTick());
            var expectedByParent = new HashMap<Integer, List<Modifier>>();
            expected.values().forEach(m -> expectedByParent.computeIfAbsent(m.getParent(), k -> new ArrayList<>()).add(m));
            expectedByParent.forEach((handle, list) -> assertEquals(
                    new HashSet<>(modifiers.getByParent(handle)), new HashSet<>(list), "parent " + handle));
            expectedByParent.forEach((handle, list) -> assertEquals(modifiers.getByParent(handle).size(), list.size(), "parent size " + handle));
            assertEquals(mirror.keySet(), expected.keySet(), "mirror tick " + ctx.getTick());
            for (var m : modifiers.getAll()) {
                var seen = mirror.get(m.getSerial());
                assertSame(seen, modifiers.getBySerial(m.getSerial()), "mirror instance " + m);
                assertFalse(differsOutsideRenewal(format, seen, m), "mirror " + m);
                assertEquals(Float.floatToRawIntBits(seen.getLastAppliedTime()), Float.floatToRawIntBits(m.getLastAppliedTime()), "mirror renewal " + m);
                assertEquals(seen.getBytes(), m.getBytes(), "mirror bytes " + m);
            }
            maxActive = Math.max(maxActive, expected.size());
        }
    }

    @DataProvider
    public Object[][] replays() {
        return new Object[][]{
                {Format.DOTA, DOTA_REPLAY},
                {Format.DOTA, "dota/s1/normal/271076032.dem"},
                {Format.DOTA, "dota/s1/normal/1697818230.dem"},
                {Format.DEADLOCK, "deadlock/351/74696322.dem"},
                {Format.DEADLOCK, "deadlock/355/110711408.dem"},
                {Format.DEADLOCK, DEADLOCK_NEWER},
        };
    }

    @Test(dataProvider = "replays", timeOut = 600_000)
    public void stateMatchesTable(Format format, String name) throws Exception {
        try (var source = new MappedFileSource(replay(name).toString())) {
            var checker = new StateChecker(format);
            new SimpleRunner(source).runWith(checker);
            System.out.printf("modifiers %s: added=%d changed=%d renewed=%d removed=%d checks=%d maxActive=%d namedAdded=%d%n",
                    name, checker.added, checker.changed, checker.renewed, checker.removed, checker.checks, checker.maxActive, checker.named);
            assertTrue(checker.failures.isEmpty(), checker.failures.toString());
            assertTrue(checker.checks > 10);
            assertTrue(checker.added > 0 && checker.removed > 0 && checker.renewed > 0);
        }
    }

    public static class PairCollector {
        final Format format;
        final Map<Integer, byte[]> last = new HashMap<>();
        final List<byte[][]> renewalPairs = new ArrayList<>();
        final List<byte[][]> otherPairs = new ArrayList<>();
        int entries, withoutRenewalField;

        PairCollector(Format format) {
            this.format = format;
        }

        @OnStringTableEntry("ActiveModifiers")
        public void onEntry(StringTable table, int index, String key, ByteString value) {
            if (value == null || value.isEmpty()) {
                last.remove(index);
                return;
            }
            var bytes = value.toByteArray();
            var previous = last.put(index, bytes);
            entries++;
            var message = format.parse(bytes);
            if (format.active.test(message) && !format.hasRenewal.test(message)) {
                withoutRenewalField++;
            }
            if (previous == null) {
                return;
            }
            var before = format.parse(previous);
            if (!format.active.test(before) || !format.active.test(message)
                    || format.serial.applyAsInt(before) != format.serial.applyAsInt(message)) {
                return;
            }
            var renewalOnly = format.withoutRenewal.apply(before).equals(format.withoutRenewal.apply(message));
            var target = renewalOnly ? renewalPairs : otherPairs;
            if (target.size() < 200) {
                target.add(new byte[][]{previous, bytes});
            }
        }
    }

    @Test(dataProvider = "replays", timeOut = 600_000)
    public void renewalComparisonOnRealEntries(Format format, String name) throws Exception {
        var collector = new PairCollector(format);
        try (var source = new MappedFileSource(replay(name).toString())) {
            new SimpleRunner(source).runWith(collector);
        }
        System.out.printf("renewal format %s: entries=%d withoutRenewalField=%d renewalPairs=%d otherPairs=%d%n",
                name, collector.entries, collector.withoutRenewalField, collector.renewalPairs.size(), collector.otherPairs.size());
        assertFalse(collector.renewalPairs.isEmpty());
        assertFalse(collector.otherPairs.isEmpty());

        var emitter = new BaseModifierEmitter() {
            @Override
            protected Modifier create(int slot, byte[] bytes) {
                throw new UnsupportedOperationException();
            }
        };
        var renewed = new ArrayList<Modifier>();
        emitter.modifiers = new Modifiers() {
            @Override
            void renew(Modifier modifier) {
                renewed.add(modifier);
            }
        };
        for (var pair : collector.renewalPairs) {
            renewed.clear();
            var old = modifierOf(format, pair[0]);
            var message = format.parse(pair[1]);
            assertTrue(old.equalsIgnoringRenewal(modifierOf(format, pair[1])));
            assertTrue(emitter.renewIfUnchanged(old, pair[1]));
            if (format.hasRenewal.test(message)) {
                assertTrue(old.getRenewalOffset() >= 0);
                assertEquals(BaseModifierEmitter.readFloat(pair[1], old.getRenewalOffset()), (float) format.renewal.applyAsDouble(message));
                assertEquals(BaseModifierEmitter.readFloat(pair[0], old.getRenewalOffset()), old.getLastAppliedTime());
                var changed = Float.floatToRawIntBits(old.getLastAppliedTime()) != Float.floatToRawIntBits((float) format.renewal.applyAsDouble(message));
                assertEquals(renewed.size(), changed ? 1 : 0);
                if (changed) {
                    assertEquals(renewed.get(0).getLastAppliedTime(), (float) format.renewal.applyAsDouble(message));
                    assertEquals(renewed.get(0).getBytes(), pair[1]);
                }
            } else {
                assertTrue(renewed.isEmpty());
            }
        }
        for (var pair : collector.otherPairs) {
            renewed.clear();
            assertFalse(modifierOf(format, pair[0]).equalsIgnoringRenewal(modifierOf(format, pair[1])));
            assertFalse(emitter.renewIfUnchanged(modifierOf(format, pair[0]), pair[1]));
            assertTrue(renewed.isEmpty());
        }
    }

    private static Modifier modifierOf(Format format, byte[] bytes) {
        var message = format.parse(bytes);
        var offset = BaseModifierEmitter.findFixed32(bytes, format.renewalField);
        assertEquals(offset >= 0, format.hasRenewal.test(message));
        return new Modifier(format.serial.applyAsInt(message), 0, 0, null, null, format.parent.applyAsInt(message), 0, 0, 0, 0,
                (float) format.renewal.applyAsDouble(message), -1, bytes, offset, message, null);
    }

    public static class UsesOnly {
        @Insert
        Modifiers modifiers;
        int max;

        @UsesModifiers
        @OnTickStart
        public void onTickStart(Context ctx, boolean synthetic) {
            max = Math.max(max, modifiers.getAll().size());
        }
    }

    @Test(timeOut = 600_000)
    public void usesModifiersPullsInEmitter() throws Exception {
        try (var source = new MappedFileSource(replay(DOTA_REPLAY).toString())) {
            var processor = new UsesOnly();
            new SimpleRunner(source).runWith(processor);
            assertTrue(processor.max > 0);
        }
    }

    @Test(timeOut = 120_000)
    public void failsOnCs2() throws Exception {
        var path = Paths.get(REPLAY_DIR, CS2_REPLAY);
        if (!Files.isDirectory(path)) {
            throw new SkipException("replay not available: " + path);
        }
        Path file;
        try (var files = Files.list(path)) {
            file = files.filter(f -> f.toString().endsWith(".dem")).sorted().findFirst().orElseThrow(() -> new SkipException("no cs2 replay"));
        }
        try (var source = new MappedFileSource(file.toString())) {
            var e = expectThrows(ClarityException.class, () -> new SimpleRunner(source).runWith(new UsesOnly()));
            assertTrue(e.getMessage().contains("ModifierEmitter"), e.getMessage());
        }
    }
}
