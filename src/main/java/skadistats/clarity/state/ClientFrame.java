package skadistats.clarity.state;

import skadistats.clarity.model.Entity;

public class ClientFrame {

    private final Entity[] entity;

    public ClientFrame(int size) {
        this.entity = new Entity[size];
    }

    public void setEntity(Entity e) {
        var eIdx = e.getIndex();
        this.entity[eIdx] = e;
    }

    public void removeEntity(Entity e) {
        var eIdx = e.getIndex();
        this.entity[eIdx] = null;
    }

    public Entity getEntity(int eIdx) {
        return entity[eIdx];
    }

    public int getSize() {
        return entity.length;
    }

    public Capsule createCapsule() {
        return new Capsule(this);
    }

    public static class Capsule {

        private final long[] uid;
        private final boolean[] active;
        private final int[] spawnGroupHandle;
        private final EntityState[] state;

        private Capsule(ClientFrame frame) {
            var size = frame.getSize();
            uid = new long[size];
            active = new boolean[size];
            spawnGroupHandle = new int[size];
            state = new EntityState[size];
            for (var i = 0; i < size; i++) {
                var e = frame.entity[i];
                if (e == null) {
                    uid[i] = -1L;
                    continue;
                }
                uid[i] = e.getUid();
                active[i] = e.isActive();
                spawnGroupHandle[i] = e.getSpawnGroupHandle();
                state[i] = e.getState().copy();
            }
        }

        public boolean isExistent(int eIdx) {
            return uid[eIdx] != -1;
        }

        public boolean isActive(int eIdx) {
            return active[eIdx];
        }

        public long getUid(int eIdx) {
            return uid[eIdx];
        }

        public int getSpawnGroupHandle(int eIdx) {
            return spawnGroupHandle[eIdx];
        }

        public EntityState getState(int eIdx) {
            return state[eIdx];
        }

    }

}
