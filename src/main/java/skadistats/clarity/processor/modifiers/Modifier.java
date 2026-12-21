package skadistats.clarity.processor.modifiers;

import skadistats.clarity.protobuf.GeneratedMessage;

import java.util.Arrays;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * An active modifier (buff or debuff), immutable; every change of the modifier is a new instance.
 * <p>
 * Handles ({@link #getParent()}, {@link #getCaster()}, {@link #getAbility()}, {@link #getAuraSource()}) are entity
 * handles; {@code 16777215} means none. Dota 2 reads the fields of {@code CDOTAModifierBuffTableEntry}, Deadlock those
 * of {@code CModifierTableEntry}.
 */
public final class Modifier {

    private final int serial;
    private final int slot;
    private final int typeId;
    private final IntFunction<String> nameResolver;
    private final int parent;
    private final int caster;
    private final int ability;
    private final int auraSource;
    private final int stackCount;
    private final float lastAppliedTime;
    private final float duration;
    private final byte[] bytes;
    private final int renewalOffset;
    private final Function<byte[], GeneratedMessage> decoder;
    private String name;
    private GeneratedMessage message;

    Modifier(int serial, int slot, int typeId, String name, IntFunction<String> nameResolver, int parent, int caster, int ability, int auraSource,
             int stackCount, float lastAppliedTime, float duration,
             byte[] bytes, int renewalOffset, GeneratedMessage message, Function<byte[], GeneratedMessage> decoder) {
        this.serial = serial;
        this.slot = slot;
        this.typeId = typeId;
        this.name = name;
        this.nameResolver = nameResolver;
        this.parent = parent;
        this.caster = caster;
        this.ability = ability;
        this.auraSource = auraSource;
        this.stackCount = stackCount;
        this.lastAppliedTime = lastAppliedTime;
        this.duration = duration;
        this.bytes = bytes;
        this.renewalOffset = renewalOffset;
        this.message = message;
        this.decoder = decoder;
    }

    Modifier renewed(float lastAppliedTime, byte[] bytes) {
        return new Modifier(serial, slot, typeId, name, nameResolver, parent, caster, ability, auraSource, stackCount,
                lastAppliedTime, duration, bytes, renewalOffset, null, decoder);
    }

    boolean equalsIgnoringRenewal(Modifier other) {
        return slot == other.slot && serial == other.serial && sameOutsideRenewal(other.bytes, other.renewalOffset);
    }

    boolean sameOutsideRenewal(byte[] otherBytes, int otherRenewalOffset) {
        if (renewalOffset != otherRenewalOffset) {
            return Arrays.equals(withoutRenewal(bytes, renewalOffset), withoutRenewal(otherBytes, otherRenewalOffset));
        }
        if (bytes.length != otherBytes.length) {
            return false;
        }
        if (renewalOffset < 0) {
            return Arrays.equals(bytes, otherBytes);
        }
        return Arrays.equals(bytes, 0, renewalOffset, otherBytes, 0, renewalOffset)
                && Arrays.equals(bytes, renewalOffset + 4, bytes.length, otherBytes, renewalOffset + 4, bytes.length);
    }

    private static byte[] withoutRenewal(byte[] bytes, int offset) {
        if (offset < 0) {
            return bytes;
        }
        var result = new byte[bytes.length - 5];
        System.arraycopy(bytes, 0, result, 0, offset - 1);
        System.arraycopy(bytes, offset + 4, result, offset - 1, bytes.length - offset - 4);
        return result;
    }

    byte[] getBytes() {
        return bytes;
    }

    int getRenewalOffset() {
        return renewalOffset;
    }

    /** @return the serial number, which identifies the modifier (Dota: {@code serial_num}, Deadlock: {@code serial_number}) */
    public int getSerial() {
        return serial;
    }

    /** @return the index of the {@code "ActiveModifiers"} table entry holding the modifier */
    public int getSlot() {
        return slot;
    }

    /** @return the modifier class, an index into the {@code "ModifierNames"} string table (Dota: {@code modifier_class}); on
     *         Deadlock the {@code modifier_subclass} token, which has no name table */
    public int getTypeId() {
        return typeId;
    }

    /**
     * @return the name from {@code "ModifierNames"}, resolved when the modifier was created, or {@code null} if the
     *         replay does not provide one (always on Deadlock) or the table had no entry for the type at that time; a
     *         missing name is looked up again on each call until it resolves, so the name stays valid after the table
     *         shrinks, for example in a removal raised by a seek
     */
    public String getName() {
        if (name == null && nameResolver != null) {
            name = nameResolver.apply(typeId);
        }
        return name;
    }

    /** @return the handle of the entity the modifier is on ({@code parent}), or {@code 16777215} for none */
    public int getParent() {
        return parent;
    }

    /** @return the handle of the entity that applied the modifier ({@code caster}), or {@code 16777215} for none */
    public int getCaster() {
        return caster;
    }

    /** @return the handle of the ability that applied the modifier ({@code ability}), or {@code 16777215} for none */
    public int getAbility() {
        return ability;
    }

    /** @return the handle of the aura's owner if the modifier comes from an aura, or {@code 16777215} for none (Dota:
     *         {@code aura_owner}, Deadlock: {@code aura_provider_ehandle}) */
    public int getAuraSource() {
        return auraSource;
    }

    /** @return the stack count ({@code stack_count}) */
    public int getStackCount() {
        return stackCount;
    }

    /** @return the game time at which the modifier was last applied or renewed. Dota calls the field {@code creation_time}, but it
     *         holds the last renewal; Deadlock calls it {@code last_applied_time} */
    public float getLastAppliedTime() {
        return lastAppliedTime;
    }

    /** @return the duration in seconds ({@code duration}), {@code -1} for a permanent modifier */
    public float getDuration() {
        return duration;
    }

    /**
     * @return the decoded engine specific message of the modifier's last ACTIVE entry; on Dota a
     *         {@code DOTAModifiers.CDOTAModifierBuffTableEntry}, on Deadlock a {@code BaseModifier.CModifierTableEntry};
     *         decoded on first use
     */
    public GeneratedMessage getMessage() {
        if (message == null) {
            message = decoder.apply(bytes);
        }
        return message;
    }

    @Override
    public String toString() {
        return "Modifier{serial=" + serial + ", slot=" + slot + ", name=" + (getName() != null ? name : "#" + typeId)
                + ", parent=" + parent + ", caster=" + caster + ", stacks=" + stackCount + "}";
    }

}
