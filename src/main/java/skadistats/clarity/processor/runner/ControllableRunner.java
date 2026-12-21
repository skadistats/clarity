package skadistats.clarity.processor.runner;

import skadistats.clarity.ClarityException;
import skadistats.clarity.source.PacketPosition;
import skadistats.clarity.source.ResetRelevantKind;
import skadistats.clarity.source.Source;

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Asynchronous runner that processes a replay in a background thread and supports
 * seeking and tick-by-tick advance via {@link #tick()}, {@link #seek(int)}, etc.
 *
 * <p>The runner does <b>not</b> own the {@link Source}: the caller is responsible
 * for closing it, but must wait for the runner thread to terminate first via
 * {@link #join()}. The recommended pattern is try-with-resources:
 *
 * <pre>{@code
 * try (var source = new MappedFileSource(path)) {
 *     var runner = new ControllableRunner(source).runWith(processor);
 *     // ... seek/tick ...
 *     runner.halt();
 *     runner.join();
 * }
 * }</pre>
 *
 * <p>Failing to close the source will leak file descriptors and memory mappings
 * until the JVM Cleaner releases them — see issue #289.
 *
 * <p><b>Threading:</b> {@link #runWith(Object...)} starts a dedicated thread ({@code clarity-runner}) that
 * runs all event listeners. {@link #seek(int)}, {@link #tick()} and {@link #setDemandedTick(int)} are meant to
 * be called from a controlling thread and synchronize with the runner thread via a lock. {@link #seek(int)}
 * and {@link #tick()} block until the runner thread has reached the requested tick, so the processors' state
 * is stable when they return. {@link #halt()}, {@link #join()}, {@link #isRunning()}, {@link #isResetting()}
 * and {@link #isAtEnd()} may be called from any thread. {@link #getTick()} is not synchronized.
 *
 * <p><b>Seek mode:</b> fixed before {@code runWith}, so the quality of a seek result depends only on the
 * configuration.
 * <ul>
 * <li>{@link #withFullPacketSeek()} (default): a seek starts from the last full packet at or before the target.
 * It is fast, even to the end of the replay without playing it, but only as exact as the replay's full packets.
 * Measured against linear playback, it is inexact on Deadlock and CS2 entities (their full packets omit fields, and
 * on Deadlock inactive entities) and on Dota and Deadlock string tables, and on old Dota replays it misses inactive
 * entities. It was exact on recent Dota entities. CS:GO replays have no full packets, so there every backward seek
 * replays from the start of the replay: exact, but slow; snapshot mode is the better choice for CS:GO.
 * {@code Resources} cannot be rebuilt
 * from a full packet: it keeps its state across the seek and applies spawn group messages leniently while the
 * seek replays, so its spawn group manifests can be incomplete after a forward seek and stale after a backward
 * seek. No snapshots are taken.</li>
 * <li>{@link #withSnapshotSeek(int)}: the runner snapshots the state of all processors implementing
 * {@link SnapshotSupport} during forward playback and a seek starts from the latest snapshot at or before the
 * target. The result equals linear playback; this was exact on Dota, CS2, Deadlock and CS:GO in our tests. A
 * tick must have been played once before snapshots cover it: a seek beyond the played part plays forward from the
 * current state or the latest snapshot, up to a full pass over the replay (0.3 s on Dota to 2.8 s on Deadlock
 * for the entity and string table processors, plus the cost of the caller's own processors). A snapshot is
 * roughly 0.6 to 3.7 MB (CS:GO 0.6, CS2 1.2, Dota 1.9 to 2.5, Deadlock 3.7), dominated by entity state, and is
 * kept for the lifetime of the runner, so a game-length replay costs about 100 to 270 MB at one snapshot per 1800
 * ticks (Deadlock the upper figure). Processors that keep state across ticks must implement
 * {@link SnapshotSupport}, otherwise that state is not rolled back.</li>
 * </ul>
 *
 * <p><b>Seek events:</b> while a seek replays ticks up to and including the target, entity events are not raised,
 * {@code OnTickStart} and {@code OnTickEnd} are not raised for the replayed ticks before the target,
 * {@code CombatLog} entries of those ticks are dropped, and {@link #getTick()} stays at the pre-seek tick until the
 * seek completes. At the {@code COMPLETE} reset phase the target tick is started ({@code OnTickStart}, and
 * {@link #getTick()} is now the target); it ends normally ({@code OnTickEnd}) before the seek returns. Message-level listeners
 * ({@code OnMessage}, embedded messages, game events, user messages, temp entities, {@code OnStringTableEntry},
 * {@code OnPlayerInfo}) do see the packets of the replayed ticks. After the replay, at the {@code COMPLETE} reset
 * phase, the entities raise the differences between the pre-seek and the post-seek state (created, deleted,
 * entered, left, updated). Where string tables are restored or applied, {@code OnStringTableTruncated} is raised
 * for tables that got smaller, then {@code OnStringTableEntry} for all entries of the restored tables, and after
 * a snapshot restore {@code OnPlayerInfo} is raised with {@code null} for players that no longer exist.
 *
 * <p><b>Tick semantics:</b> after {@code runWith}, the runner stops at the end of tick 0. {@code tick()} moves
 * to the end of the next tick, {@code seek(n)} to the end of tick {@code n}. At those points the listeners
 * have been called for the tick, including {@code OnTickEnd}.
 */
public class ControllableRunner extends AbstractFileRunner {

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition wantedTickReached = lock.newCondition();
    private final Condition moreProcessingNeeded = lock.newCondition();

    private volatile Thread runnerThread;
    private Exception runnerException;
    private boolean terminated;
    private long ticksReached;
    private Consumer<Throwable> onException;

    private final TreeSet<PacketPosition> resetRelevantPackets = new TreeSet<>();
    /* every packet starting before this offset has been seen, every packet with a tick below indexedTick is among them; seeks never jump beyond it */
    private int indexedOffset = 0;
    private int indexedTick = -1;
    private int previousLoopOffset = 0;
    private LinkedList<ResetStep> resetSteps;

    /* tick the processor is waiting at to be signaled to continue further processing */
    private volatile int upcomingTick;
    /* tick we want to be at the end of */
    private int wantedTick;
    /* tick the user wanted to be at the end of */
    private Integer demandedTick;

    private long t0;

    /* 0: full packet seek mode, otherwise snapshot seek mode with this interval in ticks */
    private int snapshotInterval;
    private final TreeMap<Integer, Snapshot> snapshots = new TreeMap<>();
    /* tick of the last packet processed by the current seek replay, -1 before the first one */
    private int replayedTick = -1;

    private record Snapshot(int tick, int offset, Object[] participantStates) {}

    private final LoopController.Func normalLoopControl = new LoopController.Func() {
        @Override
        public LoopController.Command doLoopControl(int nextTickWithData, int offset) throws Exception {
            if (!loopController.isSyncTickSeen()) {
                if (tick == -1) {
                    wantedTick = 0;
                    startNewTick(0);
                }
                return LoopController.Command.FALLTHROUGH;
            }
            upcomingTick = nextTickWithData;
            if (upcomingTick == tick) {
                return LoopController.Command.FALLTHROUGH;
            }
            endTicksUntil(tick);
            takeSnapshotIfDue(tick, offset);
            while (true) {
                if (demandedTick != null && startDemandedSeek()) {
                    return LoopController.Command.AGAIN;
                }
                if (tick != wantedTick) {
                    break;
                }
                if (log.isDebugEnabled() && t0 != 0) {
                    log.debug("now at %d. Took %d microns.", tick, (System.nanoTime() - t0) / 1000);
                    t0 = 0;
                }
                ticksReached++;
                wantedTickReached.signalAll();
                moreProcessingNeeded.await();
            }
            startNewTick(upcomingTick);
            if (wantedTick < upcomingTick) {
                return LoopController.Command.AGAIN;
            }
            return LoopController.Command.FALLTHROUGH;
        }

        private boolean startDemandedSeek() throws IOException {
            wantedTick = demandedTick;
            demandedTick = null;
            var diff = wantedTick - tick;

            if (diff >= 0 && diff <= 5) {
                return false;
            }

            var start = chooseSeekStart(diff);
            replayedTick = -1;
            resetSteps = new LinkedList<>();
            resetSteps.add(new Phase(LoopController.Command.RESET_START));
            resetSteps.addAll(start);
            resetSteps.add(new Phase(LoopController.Command.RESET_FORWARD));
            resetSteps.add(new Phase(LoopController.Command.RESET_COMPLETE));
            loopController.controllerFunc = seekLoopControl;
            return true;
        }
    };

    private final LoopController.Func seekLoopControl = new LoopController.Func() {
        @Override
        public LoopController.Command doLoopControl(int nextTickWithData, int offset) throws Exception {
            upcomingTick = nextTickWithData;
            var step = resetSteps.peekFirst();
            switch (step) {
                case Jump jump -> {
                    resetSteps.pollFirst();
                    source.setPosition(jump.offset());
                    return LoopController.Command.CONTINUE;
                }
                case Restore restore -> {
                    resetSteps.pollFirst();
                    restoreSnapshot(restore.snapshot());
                    return LoopController.Command.CONTINUE;
                }
                case Phase phase -> {
                    switch (phase.command()) {
                        case RESET_FORWARD:
                            if (replayedTick >= 0 && upcomingTick > replayedTick) {
                                takeSnapshotIfDue(replayedTick, offset);
                            }
                            if (wantedTick >= upcomingTick) {
                                replayedTick = upcomingTick;
                                return LoopController.Command.FALLTHROUGH;
                            }
                            resetSteps.pollFirst();
                            return LoopController.Command.AGAIN;
                        case RESET_COMPLETE:
                            resetSteps = null;
                            loopController.controllerFunc = normalLoopControl;
                            tick = wantedTick - 1;
                            startNewTick(upcomingTick);
                            return LoopController.Command.RESET_COMPLETE;
                        default:
                            resetSteps.pollFirst();
                            return phase.command();
                    }
                }
            }
        }
    };

    /**
     * Loop controller that serializes all loop control and reset-relevant-packet registration with the runner lock.
     */
    private class LockingLoopController extends LoopController {

        /** Internal. */
        LockingLoopController(Func controllerFunc) {
            super(controllerFunc);
        }

        @Override
        public Command doLoopControl(int nextTick, int offset) throws Exception {
            try {
                lock.lockInterruptibly();
            } catch (InterruptedException e) {
                return Command.BREAK;
            }
            try {
                if (tracksResetPackets()) {
                    advanceIndexFrontier(nextTick, offset);
                }
                return super.doLoopControl(nextTick, offset);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public boolean tracksResetPackets() {
            return snapshotInterval == 0;
        }

        @Override
        public void markResetRelevantPacket(int tick, ResetRelevantKind kind, int offset) throws IOException {
            lock.lock();
            try {
                var pp = newResetRelevantPacketPosition(tick, kind, offset);
                if (pp == null) {
                    throw new ClarityException("tried to mark non reset relevant packet");
                }
                addResetRelevant(pp);
            } finally {
                lock.unlock();
            }
        }
    }

    private void addResetRelevant(PacketPosition pp) {
        if (pp.getOffset() >= indexedOffset) {
            resetRelevantPackets.add(pp);
        }
    }

    private void advanceIndexFrontier(int tick, int offset) {
        if (offset > indexedOffset && previousLoopOffset <= indexedOffset) {
            indexedOffset = offset;
            indexedTick = tick;
        }
        previousLoopOffset = offset;
    }

    private PacketPosition newResetRelevantPacketPosition(int tick, ResetRelevantKind kind, int offset) {
        return kind == null ? null : PacketPosition.createPacketPosition(loopController.isSyncTickSeen() ? tick : -1, kind, offset);
    }

    private void takeSnapshotIfDue(int snapshotTick, int offset) {
        if (snapshotInterval == 0 || snapshots.containsKey(snapshotTick)) {
            return;
        }
        var latest = snapshots.floorKey(snapshotTick);
        if (latest != null && snapshotTick < latest + snapshotInterval) {
            return;
        }
        var participants = context.getSnapshotParticipants();
        var states = new Object[participants.size()];
        for (var i = 0; i < states.length; i++) {
            states[i] = participants.get(i).snapshot();
        }
        snapshots.put(snapshotTick, new Snapshot(snapshotTick, offset, states));
    }

    private void restoreSnapshot(Snapshot snapshot) throws IOException {
        var participants = context.getSnapshotParticipants();
        for (var i = 0; i < snapshot.participantStates().length; i++) {
            participants.get(i).restore(snapshot.participantStates()[i]);
        }
        source.setPosition(snapshot.offset());
        replayedTick = snapshot.tick();
    }

    private List<ResetStep> chooseSeekStart(int diff) throws IOException {
        if (snapshotInterval > 0) {
            var snapshot = snapshots.floorEntry(wantedTick).getValue();
            if (diff >= 0 && tick >= snapshot.tick()) {
                return List.of();
            }
            return List.of(new Restore(snapshot));
        }
        if (diff < 0 || engineType.isFullPacketSeekAllowed()) {
            return packetReplaySteps(getResetPacketsBeforeTick(wantedTick));
        }
        return List.of();
    }

    private TreeSet<PacketPosition> getResetPacketsBeforeTick(int wantedTick) throws IOException {
        if (wantedTick >= indexedTick) {
            indexPacketsThroughTick(wantedTick);
        }
        var wanted = PacketPosition.createPacketPosition(wantedTick, ResetRelevantKind.FULL_PACKET, 0);
        return new TreeSet<>(resetRelevantPackets.headSet(wanted, true));
    }

    private void indexPacketsThroughTick(int wantedTick) throws IOException {
        var backup = source.getPosition();
        source.setPosition(indexedOffset);
        var at = indexedOffset;
        var tick = indexedTick;
        try {
            while (true) {
                at = source.getPosition();
                var pi = engineType.getNextPacketInstance(source);
                tick = pi.getTick();
                if (tick > wantedTick) {
                    break;
                }
                var pp = newResetRelevantPacketPosition(tick, pi.getResetRelevantKind(), at);
                if (pp != null) {
                    addResetRelevant(pp);
                }
                pi.skip();
            }
        } catch (EOFException e) {
            tick = Integer.MAX_VALUE;
        }
        indexedOffset = at;
        indexedTick = tick;
        source.setPosition(backup);
    }

    private static List<ResetStep> packetReplaySteps(TreeSet<PacketPosition> positions) {
        var steps = new ArrayList<ResetStep>();
        steps.add(new Phase(LoopController.Command.RESET_CLEAR));
        for (var it = positions.iterator(); it.hasNext(); ) {
            var pp = it.next();
            var last = !it.hasNext();
            switch (pp.getKind()) {
                case STRINGTABLE:
                case FULL_PACKET:
                    steps.add(new Jump(pp.getOffset()));
                    steps.add(new Phase(LoopController.Command.RESET_ACCUMULATE));
                    if (last) {
                        steps.add(new Phase(LoopController.Command.RESET_APPLY));
                    }
                    break;
                case SYNC:
                    if (last) {
                        steps.add(new Jump(pp.getOffset()));
                        steps.add(new Phase(LoopController.Command.RESET_APPLY));
                    }
                    break;
            }
        }
        return steps;
    }

    private sealed interface ResetStep permits Phase, Jump, Restore {}

    private record Phase(LoopController.Command command) implements ResetStep {}

    private record Jump(int offset) implements ResetStep {}

    private record Restore(Snapshot snapshot) implements ResetStep {}

    /**
     * @param s the source to read from; the engine type is determined by reading its magic
     * @throws IOException if the source does not contain a valid replay
     */
    public ControllableRunner(Source s) throws IOException {
        super(s, s.determineEngineType());
        upcomingTick = tick;
        wantedTick = tick;
        this.loopController = new LockingLoopController(normalLoopControl);
    }

    /**
     * Seeks from the last full packet at or before the target. This is the default. It is fast, but exact only
     * where the replay's full packets are complete, and the runner takes no snapshots. See the class documentation
     * for what is exact on which engine.
     *
     * @return this runner
     * @throws IllegalStateException if the run has already been started
     */
    public ControllableRunner withFullPacketSeek() {
        checkNotStarted();
        this.snapshotInterval = 0;
        return this;
    }

    /**
     * Seeks from snapshots the runner takes of all processor state during forward playback, including the forward
     * replay of a seek. Full packets are never used in this mode, and seeks reproduce linear playback exactly.
     *
     * <p>A snapshot is taken at the end of tick 0, and then at the end of the first tick that lies at least
     * {@code intervalTicks} after the previous snapshot. The actual spacing can exceed the interval where ticks
     * carry no data. Snapshots are kept for the lifetime of the runner and never evicted, so memory use grows with
     * the length of the replay played; see the class documentation for sizes. Processors with state across ticks must
     * implement {@link SnapshotSupport}.
     *
     * @param intervalTicks the distance between two snapshots in ticks, must be positive
     * @return this runner
     * @throws IllegalArgumentException if {@code intervalTicks} is not positive
     * @throws IllegalStateException if the run has already been started
     */
    public ControllableRunner withSnapshotSeek(int intervalTicks) {
        checkNotStarted();
        if (intervalTicks <= 0) {
            throw new IllegalArgumentException("snapshot interval must be positive");
        }
        this.snapshotInterval = intervalTicks;
        return this;
    }

    /**
     * Starts processing on a new non-daemon thread named {@code clarity-runner} and returns immediately.
     * The thread runs up to the end of tick 0 and then waits for {@link #tick()}, {@link #seek(int)} or {@link #setDemandedTick(int)}.
     *
     * <p>If the runner thread terminates with an exception, it is logged, remembered, passed to the callback set
     * with {@link #setOnException(Consumer)} (not for {@link InterruptedException}), and set as the cause of the
     * {@link InterruptedException} thrown by {@link #seek(int)} and {@link #tick()}. Once the runner thread has
     * terminated for any reason, including {@link #halt()}, those methods throw instead of blocking.
     *
     * @param processors processor instances whose {@code @On*} methods are registered; arrays are flattened
     * @return this runner
     */
    public ControllableRunner runWith(final Object... processors) {
        markStarted();
        runnerThread = new Thread(() -> {
            log.debug("runner started");
            Exception failure = null;
            try {
                initAndRunWith(processors);
            } catch (Exception e) {
                failure = e;
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                } else {
                    log.error("Runner thread crashed", e);
                }
            } finally {
                lock.lock();
                try {
                    runnerException = failure instanceof InterruptedException ? null : failure;
                    terminated = true;
                    wantedTickReached.signalAll();
                } finally {
                    lock.unlock();
                }
            }
            if (failure != null && !(failure instanceof InterruptedException) && onException != null) {
                try {
                    onException.accept(failure);
                } catch (Throwable t) {
                    log.error("onException handler threw", t);
                }
            }
            log.debug("runner finished");
            runnerThread = null;
        });
        runnerThread.setName("clarity-runner");
        runnerThread.setDaemon(false);
        runnerThread.start();
        return this;
    }

    /**
     * Sets a callback invoked on the runner thread when it dies with an exception other than {@link InterruptedException}.
     *
     * @param onException the callback
     */
    public void setOnException(Consumer<Throwable> onException) {
        this.onException = onException;
    }

    /**
     * @return {@code true} while the runner is repositioning the source for a backwards or far-forward seek
     */
    public boolean isResetting() {
        lock.lock();
        try {
            return loopController.controllerFunc == seekLoopControl;
        } finally {
            lock.unlock();
        }
    }

    /**
     * @return {@code true} while the runner thread exists, i.e. from {@code runWith} until the thread has finished
     */
    public boolean isRunning() {
        return runnerThread != null;
    }

    /**
     * Requests to be positioned at the end of the given tick without waiting for it to be reached.
     * The runner thread picks the request up at its next tick boundary. Use {@link #seek(int)} to block until done.
     *
     * @param demandedTick the tick to move to, must not be negative
     * @throws IllegalArgumentException if {@code demandedTick} is negative
     */
    public void setDemandedTick(int demandedTick) {
        checkDemandedTick(demandedTick);
        lock.lock();
        try {
            this.demandedTick = demandedTick;
            t0 = System.nanoTime();
            moreProcessingNeeded.signal();
        } finally {
            lock.unlock();
        }
    }

    private static void checkDemandedTick(int demandedTick) {
        if (demandedTick < 0) {
            throw new IllegalArgumentException("tick must not be negative: " + demandedTick);
        }
    }

    private void waitForTickReached() throws InterruptedException {
        var reached = ticksReached;
        while (reached == ticksReached) {
            if (terminated) {
                throw terminatedException();
            }
            wantedTickReached.await();
        }
    }

    private InterruptedException terminatedException() {
        if (runnerException == null) {
            return new InterruptedException("Runner thread has terminated");
        }
        var e = new InterruptedException("Runner thread was terminated by an exception");
        e.initCause(runnerException);
        return e;
    }

    /**
     * Moves to the end of the given tick and blocks until it has been reached.
     *
     * <p>Seeking forward by up to 5 ticks just processes the ticks in between. Otherwise the starting point depends on
     * the seek mode. In full packet mode ({@link #withFullPacketSeek()}) the source is repositioned to the nearest
     * preceding reset-relevant packets (full packets, string tables, sync) and processing resumes from there; the
     * result is exact only where the replay's full packets are complete. In snapshot mode ({@link #withSnapshotSeek(int)})
     * the latest snapshot at or before the target is restored, or the current state is used if the target is ahead of
     * it, and the ticks up to the target are replayed; the result equals linear playback. A target beyond the last
     * snapshot is reached by playing forward from the latest snapshot or the current state. In both modes the entity
     * events of the replayed ticks are suppressed and the entity differences are raised after the seek; see the class
     * documentation for which other listeners still see the replayed packets. For a source that cannot
     * move backwards (e.g. {@link skadistats.clarity.source.InputStreamSource}), only forward seeking is possible.
     *
     * @param demandedTick the tick to move to, must not be negative
     * @throws IllegalArgumentException if {@code demandedTick} is negative
     * @throws InterruptedException if the calling thread is interrupted, or if the runner thread has terminated
     *                              (its exception, if any, is available via {@link Throwable#getCause()})
     */
    public void seek(int demandedTick) throws InterruptedException {
        checkDemandedTick(demandedTick);
        lock.lock();
        try {
            this.demandedTick = demandedTick;
            t0 = System.nanoTime();
            moreProcessingNeeded.signal();
            waitForTickReached();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Advances by one tick and blocks until the end of that tick has been reached. If the runner has not yet
     * reached the previously requested tick, waits for it first.
     *
     * @throws InterruptedException if the calling thread is interrupted, or if the runner thread has terminated
     *                              (its exception, if any, is available via {@link Throwable#getCause()})
     */
    public void tick() throws InterruptedException {
        lock.lock();
        try {
            if (tick != wantedTick) {
                waitForTickReached();
            }
            wantedTick++;
            t0 = System.nanoTime();
            moreProcessingNeeded.signal();
            waitForTickReached();
        } finally {
            lock.unlock();
        }
    }

    /**
     * @return {@code true} once the runner has reached the end of the replay data
     */
    public boolean isAtEnd() {
        return upcomingTick == Integer.MAX_VALUE;
    }

    /**
     * Interrupts the runner thread, ending the run. Does not wait; call {@link #join()} afterwards.
     */
    public void halt() {
        var t = runnerThread;
        if (t != null && t.isAlive()) {
            t.interrupt();
        }
    }

    /**
     * Waits for the runner thread to terminate. Call after {@link #halt()} before closing the {@link Source}
     * — otherwise the thread may still be reading from it. The runner thread does not end on its own at the end
     * of the replay; it keeps waiting for further commands, so call {@link #halt()} first.
     */
    public void join() throws InterruptedException {
        Thread t = runnerThread;
        if (t != null) {
            t.join();
        }
    }

    /**
     * Returns the last tick of the replay. Takes the runner lock; the source position is not changed while
     * the runner is waiting.
     *
     * @return the last tick
     * @throws RuntimeException wrapping the {@link IOException} if the last tick cannot be determined
     */
    @Override
    public int getLastTick() {
        lock.lock();
        try {
            try {
                return source.getLastTick();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        } finally {
            lock.unlock();
        }
    }

}
