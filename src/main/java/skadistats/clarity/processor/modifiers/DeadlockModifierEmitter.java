package skadistats.clarity.processor.modifiers;

import skadistats.clarity.event.Provides;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.wire.deadlock.proto.BaseModifier;

/**
 * Turns the {@code "ActiveModifiers"} entries of Deadlock replays ({@code CModifierTableEntry}) into
 * {@link Modifiers} updates; internal. Deadlock has no {@code "ModifierNames"} table, modifiers carry no name.
 */
@Provides(value = ModifierEmitter.class, engine = EngineId.DEADLOCK)
public class DeadlockModifierEmitter extends BaseModifierEmitter {

    private static final int LAST_APPLIED_TIME_FIELD = 7;

    @Override
    protected Modifier create(int slot, byte[] bytes) {
        var message = decode(bytes);
        if (message.getEntryType() != BaseModifier.MODIFIER_ENTRY_TYPE.MODIFIER_ENTRY_TYPE_ACTIVE) {
            return null;
        }
        return new Modifier(
                message.getSerialNumber(), slot, message.getModifierSubclass(), null, null,
                message.getParent(), message.getCaster(), message.getAbility(), message.getAuraProviderEhandle(),
                message.getStackCount(), message.getLastAppliedTime(), message.getDuration(),
                bytes, findFixed32(bytes, LAST_APPLIED_TIME_FIELD), message, DeadlockModifierEmitter::decode);
    }

    private static BaseModifier.CModifierTableEntry decode(byte[] bytes) {
        return parse("CModifierTableEntry", BaseModifier.CModifierTableEntry::parseFrom, bytes);
    }

}
