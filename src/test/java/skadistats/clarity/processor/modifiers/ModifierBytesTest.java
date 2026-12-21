package skadistats.clarity.processor.modifiers;

import org.testng.annotations.Test;
import skadistats.clarity.wire.dota.common.proto.DOTAModifiers;
import skadistats.clarity.wire.deadlock.proto.BaseModifier;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class ModifierBytesTest {

    private static final int DOTA_RENEWAL_FIELD = 8;
    private static final int DEADLOCK_RENEWAL_FIELD = 7;

    private static DOTAModifiers.CDOTAModifierBuffTableEntry.Builder dota(float renewal, int stacks, float duration) {
        return DOTAModifiers.CDOTAModifierBuffTableEntry.newBuilder()
                .setEntryType(DOTAModifiers.DOTA_MODIFIER_ENTRY_TYPE.DOTA_MODIFIER_ENTRY_TYPE_ACTIVE)
                .setParent(7)
                .setIndex(1)
                .setSerialNum(4)
                .setModifierClass(12)
                .setStackCount(stacks)
                .setCreationTime(renewal)
                .setDuration(duration);
    }

    private static Modifier modifier(byte[] bytes, int renewalField) {
        return new Modifier(4, 0, 0, null, null, 7, 0, 0, 0, 0, 0f, -1f,
                bytes, BaseModifierEmitter.findFixed32(bytes, renewalField), null, null);
    }

    private static boolean same(Modifier a, byte[] otherBytes, int renewalField) {
        return a.sameOutsideRenewal(otherBytes, BaseModifierEmitter.findFixed32(otherBytes, renewalField));
    }

    @Test
    public void identicalExceptRenewal() {
        var a = dota(1f, 2, 30f).buildPartial().toByteArray();
        var b = dota(9f, 2, 30f).buildPartial().toByteArray();
        assertTrue(same(modifier(a, DOTA_RENEWAL_FIELD), b, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void renewalPresentInOneOnly() {
        var with = dota(1f, 2, 30f).buildPartial().toByteArray();
        var without = dota(1f, 2, 30f).clearCreationTime().buildPartial().toByteArray();
        assertTrue(same(modifier(with, DOTA_RENEWAL_FIELD), without, DOTA_RENEWAL_FIELD));
        assertTrue(same(modifier(without, DOTA_RENEWAL_FIELD), with, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void renewalAndFieldBeforeDiffer() {
        var a = dota(1f, 2, 30f).buildPartial().toByteArray();
        var b = dota(9f, 3, 30f).buildPartial().toByteArray();
        assertFalse(same(modifier(a, DOTA_RENEWAL_FIELD), b, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void renewalAndFieldAfterDiffer() {
        var a = dota(1f, 2, 30f).buildPartial().toByteArray();
        var b = dota(9f, 2, 31f).buildPartial().toByteArray();
        assertFalse(same(modifier(a, DOTA_RENEWAL_FIELD), b, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void fieldBeforeDiffersWithRenewalAbsentInOne() {
        var a = dota(1f, 2, 30f).buildPartial().toByteArray();
        var b = dota(1f, 3, 30f).clearCreationTime().buildPartial().toByteArray();
        assertFalse(same(modifier(a, DOTA_RENEWAL_FIELD), b, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void offsetsAtDifferentPositions() {
        var a = dota(1f, 0, 30f).clearStackCount().buildPartial().toByteArray();
        var b = dota(1f, 300, 30f).buildPartial().toByteArray();
        var modifier = modifier(a, DOTA_RENEWAL_FIELD);
        assertFalse(modifier.getRenewalOffset() == BaseModifierEmitter.findFixed32(b, DOTA_RENEWAL_FIELD));
        assertFalse(same(modifier, b, DOTA_RENEWAL_FIELD));
        var c = dota(1f, 0, 30f).clearStackCount().setCreationTime(5f).buildPartial().toByteArray();
        assertTrue(same(modifier, c, DOTA_RENEWAL_FIELD));
        assertEquals(modifier.getRenewalOffset(), BaseModifierEmitter.findFixed32(c, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void withoutRenewalInBoth() {
        var a = dota(1f, 2, 30f).clearCreationTime().buildPartial().toByteArray();
        var equal = dota(1f, 2, 30f).clearCreationTime().buildPartial().toByteArray();
        var unequal = dota(1f, 3, 30f).clearCreationTime().buildPartial().toByteArray();
        var modifier = modifier(a, DOTA_RENEWAL_FIELD);
        assertEquals(modifier.getRenewalOffset(), -1);
        assertTrue(same(modifier, equal, DOTA_RENEWAL_FIELD));
        assertFalse(same(modifier, unequal, DOTA_RENEWAL_FIELD));
    }

    @Test
    public void deadlockRenewalAmongOtherFixed32Fields() {
        var base = BaseModifier.CModifierTableEntry.newBuilder()
                .setParent(7).setSerialNumber(4).setStackCount(2).setLastAppliedTime(1f).setCreationTime(3f).setDuration(30f);
        var a = base.build().toByteArray();
        var renewed = base.clone().setLastAppliedTime(9f).build().toByteArray();
        var otherCreation = base.clone().setLastAppliedTime(9f).setCreationTime(4f).build().toByteArray();
        var modifier = modifier(a, DEADLOCK_RENEWAL_FIELD);
        assertTrue(same(modifier, renewed, DEADLOCK_RENEWAL_FIELD));
        assertFalse(same(modifier, otherCreation, DEADLOCK_RENEWAL_FIELD));
    }

    @Test
    public void equalsIgnoringRenewalChecksSlotAndSerial() {
        var bytes = dota(1f, 2, 30f).buildPartial().toByteArray();
        var offset = BaseModifierEmitter.findFixed32(bytes, DOTA_RENEWAL_FIELD);
        var a = new Modifier(4, 0, 0, null, null, 7, 0, 0, 0, 0, 0f, -1f, bytes, offset, null, null);
        var otherSlot = new Modifier(4, 1, 0, null, null, 7, 0, 0, 0, 0, 0f, -1f, bytes, offset, null, null);
        var otherSerial = new Modifier(5, 0, 0, null, null, 7, 0, 0, 0, 0, 0f, -1f, bytes, offset, null, null);
        assertTrue(a.equalsIgnoringRenewal(a));
        assertFalse(a.equalsIgnoringRenewal(otherSlot));
        assertFalse(a.equalsIgnoringRenewal(otherSerial));
    }

}
