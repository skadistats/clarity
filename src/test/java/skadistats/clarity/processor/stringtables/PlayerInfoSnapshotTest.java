package skadistats.clarity.processor.stringtables;

import org.testng.annotations.Test;
import skadistats.clarity.engine.EngineType;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.model.cs.PlayerInfoType;
import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.wire.cs.cs2.proto.Cs2ClarityMessages;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;

public class PlayerInfoSnapshotTest {

    private final List<String> events = new ArrayList<>();
    private final PlayerInfo playerInfo = newPlayerInfo();
    private final StringTable table = new StringTable("userinfo", null, false, 0, 0, 0, false);

    private PlayerInfo newPlayerInfo() {
        var info = new PlayerInfo();
        try {
            var engine = (EngineType) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{EngineType.class},
                    (p, m, a) -> m.getName().equals("getId") ? EngineId.CS2 : null);
            var engineField = PlayerInfo.class.getDeclaredField("engineType");
            engineField.setAccessible(true);
            engineField.set(info, engine);
            var eventField = PlayerInfo.class.getDeclaredField("evPlayerInfo");
            eventField.setAccessible(true);
            eventField.set(info, Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{OnPlayerInfo.Event.class}, (proxy, m, a) -> {
                if (m.getName().equals("raise")) {
                    var p = (PlayerInfoType) a[1];
                    events.add(a[0] + ":" + (p == null ? null : p.getName()));
                }
                return null;
            }));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return info;
    }

    private static ByteString value(String name) {
        return Cs2ClarityMessages.PlayerInfo.newBuilder().setName(name).setXuid(1).build().toByteString();
    }

    private void entry(int index, String name) {
        playerInfo.onEntry(table, index, "k" + index, name == null ? null : value(name));
    }

    @Test
    void restoreRaisesEventsOnlyForChangesAndNullForRemovals() {
        entry(0, "a");
        entry(1, "b");
        entry(2, "c");
        var snapshot = playerInfo.snapshot();

        entry(1, "b2");
        entry(3, "d");
        events.clear();

        entry(0, "a");
        entry(1, "b");
        entry(2, "c");
        playerInfo.restore(snapshot);

        assertEquals(events, List.of("2:b", "4:null"));
        assertNotNull(playerInfo.getPlayerInfoForEntityIndex(1));
        assertEquals(playerInfo.getPlayerInfoForEntityIndex(2).getName(), "b");
        assertNull(playerInfo.getPlayerInfoForEntityIndex(4));
    }

    @Test
    void restoreDoesNotChangeSnapshot() {
        entry(0, "a");
        var snapshot = playerInfo.snapshot();
        entry(1, "b");
        playerInfo.restore(snapshot);
        entry(2, "c");
        playerInfo.restore(snapshot);
        assertNull(playerInfo.getPlayerInfoForEntityIndex(2));
        assertEquals(playerInfo.getPlayerInfoForEntityIndex(1).getName(), "a");
    }

}
