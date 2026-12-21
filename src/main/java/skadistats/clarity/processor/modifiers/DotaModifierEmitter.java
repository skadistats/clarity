package skadistats.clarity.processor.modifiers;

import skadistats.clarity.event.Provides;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.processor.stringtables.UsesStringTable;
import skadistats.clarity.event.Insert;
import skadistats.clarity.wire.dota.common.proto.DOTAModifiers;

/**
 * Turns the {@code "ActiveModifiers"} entries of Dota 2 replays ({@code CDOTAModifierBuffTableEntry}) into
 * {@link Modifiers} updates; internal. Names are resolved on creation from the {@code "ModifierNames"} string table.
 */
@Provides(value = ModifierEmitter.class, engine = {EngineId.DOTA_S1, EngineId.DOTA_S2})
@UsesStringTable("ModifierNames")
public class DotaModifierEmitter extends BaseModifierEmitter {

    private static final int CREATION_TIME_FIELD = 8;

    @Insert
    private StringTables stringTables;

    @Override
    protected Modifier create(int slot, byte[] bytes) {
        var message = decode(bytes);
        if (message.getEntryType() != DOTAModifiers.DOTA_MODIFIER_ENTRY_TYPE.DOTA_MODIFIER_ENTRY_TYPE_ACTIVE) {
            return null;
        }
        var typeId = message.getModifierClass();
        return new Modifier(
                message.getSerialNum(), slot, typeId, nameOf(typeId), this::nameOf,
                message.getParent(), message.getCaster(), message.getAbility(), message.getAuraOwner(),
                message.getStackCount(), message.getCreationTime(), message.getDuration(),
                bytes, findFixed32(bytes, CREATION_TIME_FIELD), message, DotaModifierEmitter::decode);
    }

    private String nameOf(int typeId) {
        var names = stringTables.forName("ModifierNames");
        return names != null && names.hasIndex(typeId) ? names.getNameByIndex(typeId) : null;
    }

    private static DOTAModifiers.CDOTAModifierBuffTableEntry decode(byte[] bytes) {
        return parse("CDOTAModifierBuffTableEntry", DOTAModifiers.CDOTAModifierBuffTableEntry::parseFrom, bytes);
    }

}
