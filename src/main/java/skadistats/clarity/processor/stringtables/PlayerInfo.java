package skadistats.clarity.processor.stringtables;

import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.engine.EngineType;
import skadistats.clarity.event.Insert;
import skadistats.clarity.event.InsertEvent;
import skadistats.clarity.event.Provides;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.model.cs.PlayerInfoType;
import skadistats.clarity.processor.runner.SnapshotSupport;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tracks player information from the {@code "userinfo"} string table.
 * <p>
 * Applies to {@link EngineId#CSGO} and {@link EngineId#CS2}. Active when a processor declares
 * {@link UsesPlayerInfo} or listens to {@link OnPlayerInfo}. Raises {@link OnPlayerInfo} whenever the info for an
 * entity index is added, changed or removed.
 */
@Provides(value = {UsesPlayerInfo.class, OnPlayerInfo.class}, engine = { EngineId.CSGO, EngineId.CS2})
@UsesStringTable("userinfo")
public class PlayerInfo implements SnapshotSupport {

    @Insert
    private EngineType engineType;

    @InsertEvent
    private OnPlayerInfo.Event evPlayerInfo;

    private final Map<Integer, PlayerInfoType> playerInfos = new TreeMap<>();

    /** Event handler bound by the runtime; not for direct use. */
    @OnStringTableEntry("userinfo")
    public void onEntry(StringTable table, int index, String key, ByteString value) {
        PlayerInfoType current = null;
        if (value != null && value.size() != 0) {
            switch (engineType.getId()) {
                case CSGO:
                    current = PlayerInfoType.createS1(value);
                    break;
                case CS2:
                    current = PlayerInfoType.createS2(value);
                    break;
                default:
                    throw new UnsupportedOperationException("don't know how to handle player info");
            }
        }

        var i = index + 1;
        var last = playerInfos.get(i);

        if (current == last) return;
        if (current != null && current.equals(last)) return;

        if (current == null) {
            playerInfos.remove(i);
        } else {
            playerInfos.put(i, current);
        }
        evPlayerInfo.raise(i, current);
    }

    @Override
    public Object snapshot() {
        return new HashSet<>(playerInfos.keySet());
    }

    /**
     * Runs after the string tables are restored: their re-raised {@code "userinfo"} entries have already raised
     * {@link OnPlayerInfo} for every changed entry. Removes the entries the snapshot does not hold and raises
     * {@code (index, null)} for each.
     */
    @Override
    @SuppressWarnings("unchecked")
    public void restore(Object snapshot) {
        var restored = (Set<Integer>) snapshot;
        var it = playerInfos.keySet().iterator();
        while (it.hasNext()) {
            var i = it.next();
            if (!restored.contains(i)) {
                it.remove();
                evPlayerInfo.raise(i, null);
            }
        }
    }

    @Override
    public RestoreOrder restoreOrder() {
        return RestoreOrder.OTHER;
    }

    /**
     * @param i the entity index of the player (the {@code "userinfo"} table index plus one)
     * @return the current player info for that entity index, or {@code null} if there is none
     */
    public PlayerInfoType getPlayerInfoForEntityIndex(int i) {
        return playerInfos.get(i);
    }

    /**
     * @param userId the user id to look up
     * @return the entity index of the player with that user id, or {@code null} if there is none
     */
    public Integer getEntityIndexForUserId(final int userId) {
        for (var e : playerInfos.entrySet()) {
            if (e.getValue().getUserId() == userId) {
                return e.getKey();
            }
        }
        return null;
    }

}
