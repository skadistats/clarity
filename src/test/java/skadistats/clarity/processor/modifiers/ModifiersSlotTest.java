package skadistats.clarity.processor.modifiers;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.wire.dota.common.proto.DOTAModifiers;

import java.util.ArrayList;
import java.util.List;

import java.util.concurrent.atomic.AtomicInteger;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;

public class ModifiersSlotTest {

    private Modifiers modifiers;
    private List<String> events;

    @BeforeMethod
    public void setUp() throws Exception {
        modifiers = new Modifiers();
        events = new ArrayList<>();
        inject("evAdded", new OnModifierAdded.Event() {
            public void raise(Modifier modifier) {
                events.add("A" + modifier.getSerial() + "@" + modifier.getSlot());
            }

            public boolean isListenedTo() {
                return true;
            }
        });
        inject("evChanged", new OnModifierChanged.Event() {
            public void raise(Modifier previous, Modifier current) {
                events.add("C" + current.getSerial() + "@" + previous.getSlot() + ">" + current.getSlot());
            }

            public boolean isListenedTo() {
                return true;
            }
        });
        inject("evRenewed", new OnModifierRenewed.Event() {
            public void raise(Modifier previous, Modifier current) {
                events.add("N" + current.getSerial() + "@" + current.getSlot());
            }

            public boolean isListenedTo() {
                return true;
            }
        });
        inject("evRemoved", new OnModifierRemoved.Event() {
            public void raise(Modifier modifier) {
                events.add("R" + modifier.getSerial() + "@" + modifier.getSlot());
            }

            public boolean isListenedTo() {
                return true;
            }
        });
    }

    private void inject(String field, Object event) throws Exception {
        var f = Modifiers.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(modifiers, event);
    }

    private static Modifier modifier(int serial, int slot, int parent) {
        return new Modifier(serial, slot, 0, null, null, parent, 0, 0, 0, 0, 0f, -1f, new byte[]{(byte) serial}, -1, null, null);
    }

    @Test
    public void serialMovingToAnotherSlot() {
        modifiers.put(modifier(1, 9, 7));
        modifiers.put(modifier(1, 3, 7));
        assertEquals(modifiers.getBySerial(1).getSlot(), 3);
        assertEquals(modifiers.getByParent(7).size(), 1);
        assertNull(modifiers.getInSlot(9));
        assertSame(modifiers.getInSlot(3), modifiers.getBySerial(1));
        assertEquals(events, List.of("A1@9", "C1@9>3"));

        modifiers.clear(9);
        assertNotNull(modifiers.getBySerial(1));

        modifiers.put(modifier(2, 9, 7));
        assertEquals(modifiers.getAll().size(), 2);
        assertEquals(modifiers.getByParent(7).size(), 2);
        assertEquals(events, List.of("A1@9", "C1@9>3", "A2@9"));
    }

    @Test
    public void serialMovingOntoOccupiedSlot() {
        modifiers.put(modifier(1, 9, 7));
        modifiers.put(modifier(2, 3, 8));
        modifiers.put(modifier(1, 3, 7));
        assertNull(modifiers.getBySerial(2));
        assertNull(modifiers.getInSlot(9));
        assertEquals(modifiers.getByParent(8), List.of());
        assertEquals(modifiers.getByParent(7).size(), 1);
        assertEquals(events, List.of("A1@9", "A2@3", "R2@3", "C1@9>3"));
    }

    private static byte[] entry(int serial, float renewal, int stacks) {
        return DOTAModifiers.CDOTAModifierBuffTableEntry.newBuilder()
                .setEntryType(DOTAModifiers.DOTA_MODIFIER_ENTRY_TYPE.DOTA_MODIFIER_ENTRY_TYPE_ACTIVE)
                .setParent(7).setIndex(1).setSerialNum(serial).setStackCount(stacks).setCreationTime(renewal).setDuration(30f)
                .buildPartial().toByteArray();
    }

    private static Modifier modifier(int serial, int slot, float renewal, int stacks) {
        var bytes = entry(serial, renewal, stacks);
        return new Modifier(serial, slot, 0, null, null, 7, 0, 0, 0, stacks, renewal, 30f,
                bytes, BaseModifierEmitter.findFixed32(bytes, 8), null, null);
    }

    private BaseModifierEmitter emitter() {
        var emitter = new BaseModifierEmitter() {
            @Override
            protected Modifier create(int slot, byte[] bytes) {
                var message = parse("CDOTAModifierBuffTableEntry", DOTAModifiers.CDOTAModifierBuffTableEntry::parseFrom, bytes);
                return modifier(message.getSerialNum(), slot, message.getCreationTime(), message.getStackCount());
            }
        };
        emitter.modifiers = modifiers;
        return emitter;
    }

    @Test
    public void truncateAfterMoveRemovesOnce() {
        modifiers.put(modifier(1, 9, 7));
        modifiers.put(modifier(1, 3, 7));
        modifiers.truncate(0);
        assertEquals(events, List.of("A1@9", "C1@9>3", "R1@3"));
        assertEquals(modifiers.getAll().size(), 0);
        assertEquals(modifiers.getByParent(7), List.of());
    }

    @Test
    public void moveDuringResetRaisesOneChangedOnComplete() {
        modifiers.put(modifier(1, 9, 7));
        events.clear();
        modifiers.onReset(null, ResetPhase.START);
        modifiers.put(modifier(1, 3, 7));
        assertEquals(events, List.of());
        modifiers.onReset(null, ResetPhase.COMPLETE);
        assertEquals(events, List.of("C1@9>3"));
    }

    @Test
    public void renewalOnlyRewriteRaisesOneRenewed() {
        modifiers.put(modifier(1, 3, 1f, 2));
        var renewed = modifier(1, 3, 9f, 2);
        modifiers.put(renewed);
        assertEquals(events, List.of("A1@3", "N1@3"));
        assertSame(modifiers.getBySerial(1), renewed);
        assertSame(modifiers.getInSlot(3), renewed);
        assertEquals(modifiers.getByParent(7), List.of(renewed));
    }

    @Test
    public void identicalRewriteRaisesNothingAndKeepsInstance() {
        var original = modifier(1, 3, 1f, 2);
        modifiers.put(original);
        modifiers.put(modifier(1, 3, 1f, 2));
        assertEquals(events, List.of("A1@3"));
        assertSame(modifiers.getBySerial(1), original);
        assertSame(modifiers.getInSlot(3), original);
        assertEquals(modifiers.getByParent(7), List.of(original));
    }

    @Test
    public void noEventDifferenceAtCompleteKeepsPreSeekInstance() {
        var kept = modifier(1, 3, 1f, 2);
        var renewedBefore = modifier(2, 4, 1f, 2);
        modifiers.put(kept);
        modifiers.put(renewedBefore);
        events.clear();
        modifiers.onReset(null, ResetPhase.START);
        modifiers.clear(3);
        modifiers.put(modifier(1, 3, 1f, 2));
        var renewed = modifier(2, 4, 9f, 2);
        modifiers.put(renewed);
        modifiers.onReset(null, ResetPhase.COMPLETE);
        assertEquals(events, List.of("N2@4"));
        assertSame(modifiers.getBySerial(1), kept);
        assertSame(modifiers.getInSlot(3), kept);
        assertEquals(new java.util.HashSet<>(modifiers.getByParent(7)), java.util.Set.of(kept, renewed));
        assertSame(modifiers.getBySerial(2), renewed);
    }

    @Test
    public void renewalDifferenceAtCompleteRaisesRenewed() {
        modifiers.put(modifier(1, 3, 1f, 2));
        modifiers.put(modifier(2, 4, 1f, 2));
        modifiers.put(modifier(3, 5, 1f, 2));
        events.clear();
        modifiers.onReset(null, ResetPhase.START);
        modifiers.put(modifier(1, 3, 9f, 2));
        modifiers.put(modifier(2, 4, 1f, 2));
        modifiers.put(modifier(3, 5, 9f, 3));
        modifiers.put(modifier(4, 6, 1f, 2));
        assertEquals(events, List.of());
        modifiers.onReset(null, ResetPhase.COMPLETE);
        assertEquals(events, List.of("C3@5>5", "N1@3", "A4@6"));
    }

    @Test
    public void rewriteWithOtherChangeRaisesChanged() {
        modifiers.put(modifier(1, 3, 1f, 2));
        modifiers.put(modifier(1, 3, 9f, 3));
        assertEquals(events, List.of("A1@3", "C1@3>3"));
    }

    @Test
    public void renewUpdatesStateAndRaisesRenewed() {
        var original = modifier(1, 3, 1f, 2);
        modifiers.put(original);
        var renewed = original.renewed(5f, entry(1, 5f, 2));
        modifiers.renew(renewed);
        assertEquals(events, List.of("A1@3", "N1@3"));
        assertSame(modifiers.getBySerial(1), renewed);
        assertSame(modifiers.getInSlot(3), renewed);
        assertEquals(modifiers.getByParent(7), List.of(renewed));
        assertEquals(renewed.getLastAppliedTime(), 5f);
    }

    @Test
    public void getByParentReturnsCopy() {
        modifiers.put(modifier(1, 3, 7));
        var before = modifiers.getByParent(7);
        modifiers.put(modifier(2, 4, 7));
        modifiers.clear(3);
        assertEquals(before.size(), 1);
        assertEquals(before.get(0).getSerial(), 1);
        assertEquals(modifiers.getByParent(7).size(), 1);
    }

    @Test
    public void unresolvedNameIsRetried() {
        var calls = new AtomicInteger();
        var modifier = new Modifier(1, 3, 5, null, typeId -> calls.incrementAndGet() == 1 ? null : "name_" + typeId,
                7, 0, 0, 0, 0, 0f, -1f, new byte[0], -1, null, null);
        assertNull(modifier.getName());
        assertEquals(modifier.getName(), "name_5");
        assertEquals(modifier.getName(), "name_5");
        assertEquals(calls.get(), 2);
    }

    @Test
    public void emptyValueClearsSlot() {
        var emitter = emitter();
        emitter.onTableEntry(null, 3, "k", ByteString.copyFrom(entry(1, 1f, 2)));
        assertNotNull(modifiers.getBySerial(1));
        emitter.onTableEntry(null, 3, "k", ByteString.EMPTY);
        assertNull(modifiers.getBySerial(1));
        assertNull(modifiers.getInSlot(3));
        assertEquals(modifiers.getByParent(7), List.of());
        assertEquals(events, List.of("A1@3", "R1@3"));
        emitter.onTableEntry(null, 3, "k", null);
        assertEquals(events, List.of("A1@3", "R1@3"));
    }

    @Test
    public void renewalOnlyEntryThroughEmitterRaisesRenewed() {
        var emitter = emitter();
        emitter.onTableEntry(null, 3, "k", ByteString.copyFrom(entry(1, 1f, 2)));
        emitter.onTableEntry(null, 3, "k", ByteString.copyFrom(entry(1, 9f, 2)));
        assertEquals(events, List.of("A1@3", "N1@3"));
        assertEquals(modifiers.getBySerial(1).getLastAppliedTime(), 9f);
        emitter.onTableEntry(null, 3, "k", ByteString.copyFrom(entry(1, 9f, 2)));
        assertEquals(events, List.of("A1@3", "N1@3"));
        emitter.onTableEntry(null, 3, "k", ByteString.copyFrom(entry(1, 9f, 3)));
        assertEquals(events, List.of("A1@3", "N1@3", "C1@3>3"));
    }
}
