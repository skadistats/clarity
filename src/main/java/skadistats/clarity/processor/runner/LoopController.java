package skadistats.clarity.processor.runner;

import skadistats.clarity.source.ResetRelevantKind;

import java.io.IOException;

/**
 * Internal: lets the runner steer the read loop (tick boundaries, seeking).
 */
public class LoopController {

    public enum Command {
        CONTINUE,
        BREAK,
        FALLTHROUGH,
        AGAIN,

        RESET_START,
        RESET_CLEAR,
        RESET_ACCUMULATE,
        RESET_APPLY,
        RESET_RESTORE,
        RESET_FORWARD,
        RESET_COMPLETE
    }

    public interface Func {
        Command doLoopControl(int nextTickWithData, int offset) throws Exception;
    }

    public LoopController(Func controllerFunc) {
        this.controllerFunc = controllerFunc;
    }

    protected Func controllerFunc;
    protected boolean syncTickSeen = false;

    public Command doLoopControl(int nextTickWithData, int offset) throws Exception {
        return controllerFunc.doLoopControl(nextTickWithData, offset);
    }

    public void markResetRelevantPacket(int tick, ResetRelevantKind kind, int offset) throws IOException {}

    public void restore() throws IOException {}

    /**
     * @return {@code true} if the controller needs full packets parsed and indexed as reset-relevant packets
     */
    public boolean tracksFullPackets() {
        return false;
    }

    public boolean isSyncTickSeen() {
        return syncTickSeen;
    }

    public void setSyncTickSeen(boolean syncTickSeen) {
        this.syncTickSeen = syncTickSeen;
    }

}
