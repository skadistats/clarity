package skadistats.clarity.processor.entities;

import skadistats.clarity.protobuf.ByteString;
import it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectSortedMap;
import org.slf4j.Logger;
import skadistats.clarity.ClarityException;
import skadistats.clarity.LogChannel;
import skadistats.clarity.engine.EngineType;
import skadistats.clarity.event.EventListener;
import skadistats.clarity.event.Initializer;
import skadistats.clarity.event.Insert;
import skadistats.clarity.event.InsertEvent;
import skadistats.clarity.event.Provides;
import skadistats.clarity.io.FieldChanges;
import skadistats.clarity.io.FieldReader;
import skadistats.clarity.io.MutationListener;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.logger.PrintfLoggerFactory;
import skadistats.clarity.model.DTClass;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.StringTable;
import skadistats.clarity.processor.reader.OnMessage;
import skadistats.clarity.processor.reader.OnReset;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.OnInit;
import skadistats.clarity.processor.runner.SnapshotSupport;
import skadistats.clarity.processor.sendtables.DTClasses;
import skadistats.clarity.processor.sendtables.OnDTClassesComplete;
import skadistats.clarity.processor.sendtables.UsesDTClasses;
import skadistats.clarity.processor.stringtables.OnStringTableCreated;
import skadistats.clarity.processor.stringtables.OnStringTableEntry;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.state.BaselineRegistry;
import skadistats.clarity.state.ClientFrame;
import skadistats.clarity.state.EntityRegistry;
import skadistats.clarity.state.EntityState;
import skadistats.clarity.state.StateMutation;
import skadistats.clarity.util.FieldPathUtil;
import skadistats.clarity.util.StateDifferenceEvaluator;
import skadistats.clarity.wire.shared.common.proto.CommonNetMessages;
import skadistats.clarity.wire.shared.common.proto.CommonNetworkBaseTypes;
import skadistats.clarity.wire.shared.demo.proto.Demo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Tracks the entities of the replay and raises the {@code @OnEntity*} events as
 * {@code CSVCMsg_PacketEntities} messages are processed. Entities are held in a table indexed by
 * entity index; each is represented by a persistent {@link Entity} whose state is updated in place.
 * Entities of classes rejected by the context's entity filter are skipped and never appear.
 *
 * <p>Declare {@link UsesEntities} on your processor and obtain the instance with an
 * {@code @Insert Entities entities} field or {@code ctx.getProcessor(Entities.class)}.
 *
 * @see OnEntityCreated
 * @see OnEntityUpdated
 * @see OnEntityDeleted
 */
@Provides({
        UsesEntities.class,
        OnEntityCreated.class,
        OnEntityUpdated.class,
        OnEntityPropertyCountChanged.class,
        OnEntityDeleted.class,
        OnEntityEntered.class,
        OnEntityLeft.class,
        OnEntityUpdatesCompleted.class
})
@UsesDTClasses
public class Entities implements SnapshotSupport {

    /** Name of the string table holding the per-class instance baselines. */
    public static final String BASELINE_TABLE = "instancebaseline";

    private static final int DEFERRED_MESSAGE_MAX = 20;

    private static final Logger log = PrintfLoggerFactory.getLogger(LogChannel.entities);

    private int entityCount;
    @SuppressWarnings("rawtypes")
    private FieldReader fieldReader;
    private int[] deletions;
    private int entitiesServerTick;
    private int serverTick;
    private final EntityRegistry entityRegistry = new EntityRegistry();

    private BaselineRegistry baselineRegistry;

    private ClientFrame entities;
    private DTClass[] skippedClass;
    private Predicate<DTClass> entityFilter;

    private boolean resetInProgress;
    private ClientFrame.Capsule resetCapsule;

    private final List<Runnable> queuedUpdates = new ArrayList<>();
    private final BitSet inactiveEntities = new BitSet();
    private final NonTransmittedSets nonTransmittedSets = new NonTransmittedSets();

    private MutationListener mutationListener;

    private final Int2ObjectSortedMap<CommonNetMessages.CSVCMsg_PacketEntities> deferredMessages = new Int2ObjectAVLTreeMap<>();

    @Insert
    private Context context;
    @Insert
    private EngineType engineType;
    @Insert
    private DTClasses dtClasses;
    @Insert
    private StringTables stringTables;

    @InsertEvent
    private OnEntityCreated.Event evCreated;
    @InsertEvent
    private OnEntityUpdated.Event evUpdated;
    @InsertEvent
    private OnEntityPropertyCountChanged.Event evPropertyCountChanged;
    @InsertEvent
    private OnEntityDeleted.Event evDeleted;
    @InsertEvent
    private OnEntityEntered.Event evEntered;
    @InsertEvent
    private OnEntityLeft.Event evLeft;
    @InsertEvent
    private OnEntityUpdatesCompleted.Event evUpdatesCompleted;

    /** Runtime hook: installs the {@code classPattern} filter of a {@link OnEntityCreated} listener. */
    @Initializer(OnEntityCreated.class)
    public void initOnEntityCreated(final EventListener<OnEntityCreated> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityCreated.Filter) e -> matcher.matches(e.getDtClass()));
        }
    }

    /** Runtime hook: installs the {@code classPattern} filter of a {@link OnEntityDeleted} listener. */
    @Initializer(OnEntityDeleted.class)
    public void initOnEntityDeleted(final EventListener<OnEntityDeleted> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityDeleted.Filter) e -> matcher.matches(e.getDtClass()));
        }
    }

    /** Runtime hook: installs the {@code classPattern} filter of a {@link OnEntityUpdated} listener. */
    @Initializer(OnEntityUpdated.class)
    public void initOnEntityUpdated(final EventListener<OnEntityUpdated> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityUpdated.Filter) (e, fps, n) -> matcher.matches(e.getDtClass()));
        }
    }

    /** Runtime hook: installs the {@code classPattern} filter of an {@link OnEntityPropertyCountChanged} listener. */
    @Initializer(OnEntityPropertyCountChanged.class)
    public void initPropertyCountChanged(final EventListener<OnEntityPropertyCountChanged> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityPropertyCountChanged.Filter) e -> matcher.matches(e.getDtClass()));
        }
    }

    /** Runtime hook: installs the {@code classPattern} filter of a {@link OnEntityEntered} listener. */
    @Initializer(OnEntityEntered.class)
    public void initOnEntityEntered(final EventListener<OnEntityEntered> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityEntered.Filter) e -> matcher.matches(e.getDtClass()));
        }
    }

    /** Runtime hook: installs the {@code classPattern} filter of a {@link OnEntityLeft} listener. */
    @Initializer(OnEntityLeft.class)
    public void initOnEntityLeft(final EventListener<OnEntityLeft> listener) {
        var classPattern = listener.getAnnotation().classPattern();
        if (!".*".equals(classPattern)) {
            final var matcher = classPatternMatchers.computeIfAbsent(classPattern, ClassPatternMatcher::new);
            listener.setFilter((OnEntityLeft.Filter) e -> matcher.matches(e.getDtClass()));
        }
    }

    /**
     * Lazily-compiled Pattern + per-DTClass match cache, shared across all
     * entity-event listeners that use the same classPattern string. The match
     * result depends only on (classPattern, DTClass), so listeners for different
     * event types (Created/Updated/Deleted/...) with the same pattern share
     * one entry. The Pattern itself is only compiled on the first cache miss —
     * if no entity ever needs to be matched (e.g. the listener fires for a
     * DTClass that's already cached by an earlier listener, or never fires at
     * all), the regex is never compiled.
     */
    private static final class ClassPatternMatcher {
        private final String classPattern;
        private Pattern pattern;
        private final IdentityHashMap<DTClass, Boolean> cache = new IdentityHashMap<>();
        ClassPatternMatcher(String classPattern) { this.classPattern = classPattern; }
        boolean matches(DTClass dtClass) {
            var hit = cache.get(dtClass);
            if (hit == null) {
                if (pattern == null) pattern = Pattern.compile(classPattern);
                hit = pattern.matcher(dtClass.getDtName()).matches();
                cache.put(dtClass, hit);
            }
            return hit;
        }
    }

    private final Map<String, ClassPatternMatcher> classPatternMatchers = new HashMap<>();


    /** Runtime hook: allocates the entity table. */
    @OnInit
    public void onInit() {
        entityCount = 1 << engineType.getIndexBits();
        entities = new ClientFrame(entityCount);
        deletions = new int[entityCount];
        skippedClass = new DTClass[entityCount];
        entityFilter = context.getEntityFilter();
    }

    /** Runtime hook: creates the field reader. */
    @OnDTClassesComplete
    public void onDTClassesComplete() {
        fieldReader = context.newFieldReader();
    }

    /** Runtime hook: handles reset (seek) phases; events are suppressed during the reset and the net difference is raised on completion. */
    @OnReset
    public void onReset(Demo.CDemoStringTables packet, ResetPhase phase) {
        switch (phase) {
            case START:
                resetInProgress = true;
                resetCapsule = entities.createCapsule();
                break;

            case CLEAR:
                entities = new ClientFrame(entityCount);
                inactiveEntities.clear();
                baselineRegistry.clear();
                deferredMessages.clear();
                nonTransmittedSets.clear();
                Arrays.fill(skippedClass, null);
                break;

            case COMPLETE:
                resetInProgress = false;

                //updateEventDebug = true;

                Entity entity;
                for (var eIdx = 0; eIdx < entityCount; eIdx++) {
                    entity = entities.getEntity(eIdx);
                    if (resetCapsule.isExistent(eIdx)) {
                        if (entity == null || entity.getUid() != resetCapsule.getUid(eIdx)) {
                            var deletedEntity = entityRegistry.get(resetCapsule.getUid(eIdx));
                            deletedEntity.setActive(false);
                            if (resetCapsule.isActive(eIdx)) {
                                emitLeftEvent(deletedEntity);
                            }
                            deletedEntity.setExistent(false);
                            emitDeletedEvent(deletedEntity);
                        }
                    }
                    if (entity != null) {
                        if (!resetCapsule.isExistent(eIdx) || entity.getUid() != resetCapsule.getUid(eIdx)) {
                            emitCreatedEvent(entity);
                            if (entity.isActive()) {
                                emitEnteredEvent(entity);
                            }
                        } else {
                            var wasActive = resetCapsule.isActive(eIdx);
                            if (!wasActive && entity.isActive()) {
                                emitEnteredEvent(entity);
                            }
                            emitCompleteEntityChangeUpdatedEvents(resetCapsule.getState(eIdx), entity);
                            if (wasActive && !entity.isActive()) {
                                emitLeftEvent(entity);
                            }
                        }
                    }
                }

                resetCapsule = null;

                //updateEventDebug = false;

                evUpdatesCompleted.raise();
                break;
        }
    }

    private record EntitiesSnapshot(
            ClientFrame.Capsule frame,
            BaselineRegistry.Snapshot baselines,
            Int2ObjectSortedMap<CommonNetMessages.CSVCMsg_PacketEntities> deferredMessages,
            DTClass[] skippedClass,
            int serverTick,
            int entitiesServerTick,
            Int2ObjectSortedMap<BitSet> nonTransmittedSets,
            BitSet inactiveEntities
    ) {
    }

    /** Copies the entity table, baselines, deferred messages, skipped classes, server ticks, non-transmitted sets and the inactive set; to be taken at tick end. */
    @Override
    public Object snapshot() {
        return new EntitiesSnapshot(
                entities.createCapsule(),
                baselineRegistry != null ? baselineRegistry.snapshot() : null,
                new Int2ObjectAVLTreeMap<>(deferredMessages),
                skippedClass.clone(),
                serverTick,
                entitiesServerTick,
                nonTransmittedSets.snapshot(),
                (BitSet) inactiveEntities.clone()
        );
    }

    /**
     * Reinstalls a snapshot into the persistent {@link Entity} objects, which are looked up by uid and
     * keep their identity. Raises no events. Leaves the seek control state ({@code resetInProgress},
     * {@code resetCapsule}) untouched.
     */
    @Override
    public void restore(Object snapshot) {
        var s = (EntitiesSnapshot) snapshot;
        var frame = new ClientFrame(entityCount);
        var capsule = s.frame;
        for (var eIdx = 0; eIdx < entityCount; eIdx++) {
            if (!capsule.isExistent(eIdx)) {
                continue;
            }
            var entity = entityRegistry.get(capsule.getUid(eIdx));
            entity.setState(copyState(capsule.getState(eIdx)));
            entity.setExistent(true);
            entity.setActive(capsule.isActive(eIdx));
            entity.setSpawnGroupHandle(capsule.getSpawnGroupHandle(eIdx));
            frame.setEntity(entity);
        }
        entities = frame;
        baselineRegistry = s.baselines != null
                ? BaselineRegistry.fromSnapshot(s.baselines, stringTables.forName(BASELINE_TABLE))
                : null;
        deferredMessages.clear();
        deferredMessages.putAll(s.deferredMessages);
        System.arraycopy(s.skippedClass, 0, skippedClass, 0, entityCount);
        serverTick = s.serverTick;
        entitiesServerTick = s.entitiesServerTick;
        nonTransmittedSets.restore(s.nonTransmittedSets);
        inactiveEntities.clear();
        inactiveEntities.or(s.inactiveEntities);
    }

    @Override
    public RestoreOrder restoreOrder() {
        return RestoreOrder.ENTITIES;
    }

    private void emitCompleteEntityChangeUpdatedEvents(EntityState oldState, Entity entity) {
        if (resetInProgress || (!evUpdated.isListenedTo() && !evPropertyCountChanged.isListenedTo())) {
            return;
        }
        List<FieldPath> changedFieldPaths = new ArrayList<>();
        var countChanged = new boolean[]{false};
        new StateDifferenceEvaluator(oldState, entity.getState()) {
            @Override
            protected void onPropertiesDeleted(List<FieldPath> fieldPaths) {
                countChanged[0] = true;
            }
            @Override
            protected void onPropertiesAdded(List<FieldPath> fieldPaths) {
                countChanged[0] = true;
                changedFieldPaths.addAll(fieldPaths);
            }
            @Override
            protected void onPropertyChanged(FieldPath fieldPath) {
                changedFieldPaths.add(fieldPath);
            }
        }.work();
        if (countChanged[0]) {
            emitPropertyCountChangedEvent(entity);
        }
        if (!changedFieldPaths.isEmpty()) {
            changedFieldPaths.sort(FieldPathUtil::compare);
            emitUpdatedEvent(entity, changedFieldPaths.toArray(new FieldPath[0]));
        }
    }

    /** Runtime hook: sets up the baseline registry. */
    @OnStringTableCreated
    public void onStringTableCreated(int numTables, StringTable table) {
        if (!BASELINE_TABLE.equals(table.getName())) {
            return;
        }
        baselineRegistry = new BaselineRegistry(table, entityCount);
    }

    /** Runtime hook: tracks baseline table entries. */
    @OnStringTableEntry(BASELINE_TABLE)
    public void onBaselineEntry(StringTable table, int index, String key, ByteString value) {
        baselineRegistry.markClassBaselineDirty(index);
        var separatorIdx = key.indexOf(':');
        if (separatorIdx != -1) {
            // alternate baseline, do not register
            return;
        }
        baselineRegistry.updateClassBaselineIndex(Integer.parseInt(key), index);
    }

    /** Runtime hook: records the current server tick. */
    @OnMessage(CommonNetworkBaseTypes.CNETMsg_Tick.class)
    public void onMessage(CommonNetworkBaseTypes.CNETMsg_Tick message) {
        serverTick = message.getTick();
    }

    boolean debug = false;
    boolean updateEventDebug = false;

    void debugUpdateEvent(String which, Entity entity) {
        if (!updateEventDebug) return;
        log.info("\t%6s: index: %4d, serial: %03x, handle: %7d, class: %s",
                which,
                entity.getIndex(),
                entity.getSerial(),
                entity.getHandle(),
                entity.getDtClass().getDtName()
        );
    }

    private void queueUpdate(Runnable update) {
        queuedUpdates.add(update);
    }

    /** Runtime hook: applies a packet-entities message, or defers it until its delta base tick has been reached. */
    @OnMessage(CommonNetMessages.CSVCMsg_PacketEntities.class)
    public void onPacketEntities(CommonNetMessages.CSVCMsg_PacketEntities message) {
        if (message.getIsDelta()) {
            if (serverTick == message.getDeltaFrom()) {
                throw new ClarityException("received self-referential delta update for tick %d", serverTick);
            }
            if (entitiesServerTick < message.getDeltaFrom()) {
                log.debug("defer message with delta from %d at %d, since we are only at %d", message.getDeltaFrom(), serverTick, entitiesServerTick);
                deferredMessages.put(serverTick, message);
                if (deferredMessages.size() > DEFERRED_MESSAGE_MAX) {
                    log.warn("more than %d deferred messages, forcing execution, here be dragons", DEFERRED_MESSAGE_MAX);
                    deferredMessages.forEach((deferredMessageTick, deferredMessage) -> {
                        log.warn("forcing executing deferred message with delta %d, we are now at tick %d", deferredMessage.getDeltaFrom(), deferredMessageTick);
                        processAndRunPacketEntities(deferredMessage, deferredMessageTick);
                    });
                    deferredMessages.clear();
                }
                return;
            }
        } else if (!deferredMessages.isEmpty()) {
            log.debug("received full packet, disposing deferred message");
            deferredMessages.clear();
        }
        if (!deferredMessages.isEmpty()) {
            var deferredToExecute = deferredMessages.headMap(serverTick);
            if (!deferredToExecute.isEmpty()) {
                log.debug("server is now at tick %d", serverTick);
                deferredToExecute.forEach((deferredMessageTick, deferredMessage) -> {
                    log.debug("executing deferred message with delta %d, we are now at tick %d", deferredMessage.getDeltaFrom(), deferredMessageTick);
                    processAndRunPacketEntities(deferredMessage, deferredMessageTick);
                });
                deferredToExecute.clear();
            }
        }
        processAndRunPacketEntities(message, serverTick);
    }

    private void processAndRunPacketEntities(CommonNetMessages.CSVCMsg_PacketEntities message, int serverTick) {
        try {
            var nonTransmitted = processPacketEntities(message, serverTick);
            entitiesServerTick = serverTick;
            log.debug("executing %d changes", queuedUpdates.size());
            queuedUpdates.forEach(Runnable::run);
            if (nonTransmitted != null) {
                executeReconcileDeletions(nonTransmitted);
            }
            if (!resetInProgress) {
                evUpdatesCompleted.raise();
            }
        } finally {
            queuedUpdates.clear();
        }
    }

    private void executeReconcileDeletions(BitSet nonTransmitted) {
        for (var eIdx = inactiveEntities.nextSetBit(0); eIdx >= 0; eIdx = inactiveEntities.nextSetBit(eIdx + 1)) {
            if (!nonTransmitted.get(eIdx)) {
                executeEntityDelete(entities.getEntity(eIdx));
            }
        }
    }

    private BitSet processPacketEntities(CommonNetMessages.CSVCMsg_PacketEntities message, int actualTick) {
        if (log.isDebugEnabled()) {
            log.debug(
                    "processing packet entities: now: %6d, delta-from: %6d, update-count: %5d, baseline: %d, update-baseline: %5s",
                    actualTick,
                    message.getDeltaFrom(),
                    message.getUpdatedEntries(),
                    message.getBaseline(),
                    message.getUpdateBaseline()
            );
        }

        if (!message.getIsDelta()) {
            queueUpdate(() -> baselineRegistry.clearEntityBaselines());
        }
        if (message.getUpdateBaseline()) {
            queueUpdate(() -> baselineRegistry.switchEntityBaselines(message.getBaseline()));
        }

        for (var ab : message.getAlternateBaselinesList()) {
            baselineRegistry.updateEntityAlternateBaselineIndex(ab.getEntityIndex(), ab.getBaselineIndex());
        }

        var stream = BitStream.createBitStream(message.getEntityData());

        var updateCount = message.getUpdatedEntries();
        int updateType;
        var eIdx = -1;
        Entity eEnt;

        while (updateCount-- != 0) {
            eIdx += stream.readUBitVar() + 1;
            eEnt = entities.getEntity(eIdx);

            updateType = stream.readUBitInt(2);
            switch (updateType) {

                case 2: // CREATE
                    var dtClassId = stream.readUBitInt(dtClasses.getClassBits());
                    var dtClass = dtClasses.forClassId(dtClassId);
                    if (dtClass == null) {
                        throw new ClarityException("class for new entity %d is %d, but no dtClass found!.", eIdx, dtClassId);
                    }
                    var serial = stream.readUBitInt(engineType.getSerialBits());
                    int spawnGroupHandle = 0;
                    if (engineType.getId().hasSpawnGroups()) {
                        spawnGroupHandle = stream.readVarUInt();
                    }
                    if (entityFilter != null && !entityFilter.test(dtClass)) {
                        skippedClass[eIdx] = dtClass;
                        fieldReader.skipFields(stream, dtClass);
                        if (eEnt != null) {
                            queueEntityLeave(eEnt);
                            queueEntityDelete(eEnt);
                        }
                        if (message.getUpdateBaseline()) {
                            var idx = eIdx;
                            queueUpdate(() -> baselineRegistry.updateEntityBaseline(message.getBaseline(), idx, -1, null));
                        }
                        break;
                    }
                    skippedClass[eIdx] = null;
                    if (eEnt != null) {
                        var handle = engineType.handleForIndexAndSerial(eIdx, serial);
                        if (eEnt.getUid() == Entity.uid(dtClassId, handle)) {
                            queueEntityRecreate(eEnt, message, stream);
                            break;
                        }
                        queueEntityLeave(eEnt);
                        queueEntityDelete(eEnt);
                    }
                    queueEntityCreate(eIdx, serial, spawnGroupHandle, dtClass, message, stream);
                    break;

                case 0: // UPDATE
                    if (eEnt == null) {
                        var skipped = skippedClass[eIdx];
                        if (skipped == null) {
                            throw new ClarityException("Entity not found for update at index %d. Entity update cannot be parsed!", eIdx);
                        }
                        if (message.getHasPvsVisBits() != 0) {
                            var pvs = stream.readUBitInt(2);
                            if ((pvs & 0x01) == 1) {
                                break;
                            }
                        }
                        fieldReader.skipFields(stream, skipped);
                        break;
                    }
                    if (message.getHasPvsVisBits() != 0) {
                        var pvs = stream.readUBitInt(2);
                        var active = (pvs & 0x02) != 0;
                        var hasData = (pvs & 0x01) == 0;
                        if (active && !eEnt.isActive()) {
                            queueEntityEnter(eEnt);
                            if (hasData) queueEntityUpdate(eEnt, stream, false);
                        } else if (!active && eEnt.isActive()) {
                            if (hasData) queueEntityUpdate(eEnt, stream, false);
                            queueEntityLeave(eEnt);
                        } else if (hasData) {
                            queueEntityUpdate(eEnt, stream, !active);
                        }
                        break;
                    }
                    queueEntityUpdate(eEnt, stream, false);
                    break;

                case 1: // LEAVE
                    if (eEnt != null) {
                        queueEntityLeave(eEnt);
                    }
                    break;

                case 3: // DELETE
                    if (eEnt != null) {
                        queueEntityLeave(eEnt);
                        queueEntityDelete(eEnt);
                    } else if (skippedClass[eIdx] != null) {
                        skippedClass[eIdx] = null;
                    }
                    break;
            }
        }

        BitSet nonTransmittedSet = null;
        if (message.hasNonTransmittedEntities()) {
            var nonTransmitted = message.getNonTransmittedEntities();
            nonTransmittedSet = nonTransmittedSets.apply(actualTick, message.getIsDelta(), message.getDeltaFrom(), nonTransmitted.getHeaderCount(), nonTransmitted.getData());
            if (nonTransmittedSet == null) {
                log.debug("no non-transmitted set for base tick %d at tick %d, skipping reconcile", message.getDeltaFrom(), actualTick);
            }
        } else if (message.getIsDelta() && engineType.shouldHandleDeletions(stream)) {
            var n = fieldReader.readDeletions(stream, engineType.getIndexBits(), deletions);
            for (var i = 0; i < n; i++) {
                eIdx = deletions[i];
                eEnt = entities.getEntity(eIdx);
                if (eEnt != null) {
                    queueEntityLeave(eEnt);
                    queueEntityDelete(eEnt);
                } else if (skippedClass[eIdx] != null) {
                    skippedClass[eIdx] = null;
                }
            }
        }

        log.debug("update finished for tick %d", actualTick);
        return nonTransmittedSet;
    }

    private void queueEntityCreate(int eIdx, int serial, int spawnGroupHandle, DTClass dtClass, CommonNetMessages.CSVCMsg_PacketEntities message, BitStream stream) {
        var baseline = getBaseline(dtClass.getClassId(), message.getBaseline(), eIdx, message.getIsDelta());
        var newState = copyState(baseline);
        BiConsumer<FieldPath, StateMutation> onCreate = mutationListener != null ? (fp, m) -> mutationListener.onSetupMutation(newState, fp, m) : null;
        fieldReader.readFields(stream, dtClass, newState, debug, onCreate);
        queueUpdate(() -> executeEntityCreate(eIdx, serial, spawnGroupHandle, dtClass, message, newState));
    }

    private void executeEntityCreate(int eIdx, int serial, int spawnGroupHandle, DTClass dtClass, CommonNetMessages.CSVCMsg_PacketEntities message, EntityState newState) {
        var entity = entityRegistry.create(
                dtClass.getClassId(),
                eIdx, serial,
                engineType.handleForIndexAndSerial(eIdx, serial),
                spawnGroupHandle,
                dtClass);
        entity.setExistent(true);
        entity.setState(newState);
        entities.setEntity(entity);
        logModification("CREATE", entity);
        emitCreatedEvent(entity);
        executeEntityEnter(entity);
        if (message.getUpdateBaseline()) {
            baselineRegistry.updateEntityBaseline(
                    message.getBaseline(),
                    eIdx,
                    dtClass.getClassId(),
                    copyState(newState)
            );
        }
    }

    private void queueEntityRecreate(Entity entity, CommonNetMessages.CSVCMsg_PacketEntities message, BitStream stream) {
        var dtClass = entity.getDtClass();
        var baseline = getBaseline(dtClass.getClassId(), message.getBaseline(), entity.getIndex(), message.getIsDelta());
        var newState = copyState(baseline);
        BiConsumer<FieldPath, StateMutation> onRecreate = mutationListener != null ? (fp, m) -> mutationListener.onSetupMutation(newState, fp, m) : null;
        fieldReader.readFields(stream, dtClass, newState, debug, onRecreate);
        queueUpdate(() -> executeEntityRecreate(entity, message, newState));
    }

    private void executeEntityRecreate(Entity entity, CommonNetMessages.CSVCMsg_PacketEntities message, EntityState newState) {
        var oldState = entity.getState();
        var wasActive = entity.isActive();
        var eIdx = entity.getIndex();

        entity.setState(newState);
        entity.setActive(true);
        inactiveEntities.clear(eIdx);
        logModification("RECREATE", entity);
        if (message.getUpdateBaseline()) {
            baselineRegistry.updateEntityBaseline(
                    message.getBaseline(),
                    eIdx,
                    entity.getDtClass().getClassId(),
                    copyState(newState)
            );
        }
        if (!wasActive) {
            emitEnteredEvent(entity);
        }
        emitCompleteEntityChangeUpdatedEvents(oldState, entity);
    }

    private void queueEntityUpdate(Entity entity, BitStream stream, boolean silent) {
        var state = entity.getState();
        BiConsumer<FieldPath, StateMutation> onUpdate = mutationListener != null ? (fp, m) -> mutationListener.onUpdateMutation(state, fp, m) : null;
        var changes = fieldReader.readFields(stream, entity.getDtClass(), state, debug, onUpdate);
        var capacityChanged = changes.capacityChanged();
        queueUpdate(() -> executeEntityUpdate(entity, changes, silent, capacityChanged));
    }

    private void executeEntityUpdate(Entity entity, FieldChanges<?> changes, boolean silent, boolean capacityChanged) {
        assert silent || (entity.isExistent() && entity.isActive());
        logModification("UPDATE", entity);
        if (!silent) {
            if (capacityChanged) {
                emitPropertyCountChangedEvent(entity);
            }
            emitUpdatedEvent(entity, changes.getFieldPaths());
        }
    }

    private void queueEntityEnter(Entity entity) {
        queueUpdate(() -> executeEntityEnter(entity));
    }

    private void executeEntityEnter(Entity entity) {
        if (entity.isActive()) return;
        entity.setActive(true);
        inactiveEntities.clear(entity.getIndex());
        logModification("ENTER", entity);
        emitEnteredEvent(entity);
    }

    private void queueEntityLeave(Entity entity) {
        queueUpdate(() -> executeEntityLeave(entity));
    }

    private void executeEntityLeave(Entity entity) {
        if (!entity.isActive()) return;
        entity.setActive(false);
        inactiveEntities.set(entity.getIndex());
        logModification("LEAVE", entity);
        emitLeftEvent(entity);
    }

    private void queueEntityDelete(Entity entity) {
        queueUpdate(() -> executeEntityDelete(entity));
    }

    private void executeEntityDelete(Entity entity) {
        assert entity.isExistent();
        entity.setExistent(false);
        entities.removeEntity(entity);
        inactiveEntities.clear(entity.getIndex());
        baselineRegistry.clearEntityAlternateBaselineIndex(entity.getIndex());
        logModification("DELETE", entity);
        emitDeletedEvent(entity);
    }

    private void emitCreatedEvent(Entity entity) {
        if (resetInProgress || !evCreated.isListenedTo()) return;
        debugUpdateEvent("CREATE", entity);
        evCreated.raise(entity);
    }

    private void emitEnteredEvent(Entity entity) {
        if (resetInProgress || !evEntered.isListenedTo()) return;
        debugUpdateEvent("ENTER", entity);
        evEntered.raise(entity);
    }

    private void emitUpdatedEvent(Entity entity, FieldPath[] updatedFieldPaths) {
        if (resetInProgress || !evUpdated.isListenedTo()) return;
        debugUpdateEvent("UPDATE", entity);
        evUpdated.raise(entity, updatedFieldPaths, updatedFieldPaths.length);
    }

    private void emitPropertyCountChangedEvent(Entity entity) {
        if (resetInProgress || !evPropertyCountChanged.isListenedTo()) return;
        debugUpdateEvent("PROPERTYCOUNTCHANGE", entity);
        evPropertyCountChanged.raise(entity);
    }

    private void emitLeftEvent(Entity entity) {
        if (resetInProgress || !evLeft.isListenedTo()) return;
        debugUpdateEvent("LEAVE", entity);
        evLeft.raise(entity);
    }

    private void emitDeletedEvent(Entity entity) {
        if (resetInProgress || !evDeleted.isListenedTo()) return;
        debugUpdateEvent("DELETE", entity);
        evDeleted.raise(entity);
    }

    private void logModification(String which, Entity entity) {
        if (!log.isDebugEnabled()) return;
        log.debug("\t%6s: index: %4d, serial: %03x, handle: %7d, class: %s",
                which,
                entity.getIndex(),
                entity.getSerial(),
                entity.getHandle(),
                entity.getDtClass().getDtName()
        );
    }

    private EntityState getBaseline(int clsId, int baseline, int entityIdx, boolean delta) {
        EntityState s;
        if (delta) {
            s = baselineRegistry.getEntityBaselineState(entityIdx, baseline, clsId);
            if (s != null) {
                return s;
            }
        }
        var cls = dtClasses.forClassId(clsId);
        if (cls == null) {
            throw new ClarityException("DTClass for id %d not found.", clsId);
        }
        var baselineIdx = baselineRegistry.getClassBaselineIndex(clsId, entityIdx);
        if (baselineIdx == -1) {
            log.error("Baseline index for class %s (%d) not found. Continuing anyway, but data might be missing!", cls.getDtName(), clsId);
            return newEmptyState(cls);
        }
        s = baselineRegistry.getClassBaselineState(baselineIdx);
        if (s != null) {
            return s;
        }
        var raw = baselineRegistry.getClassBaselineData(baselineIdx);
        if (raw == null || raw.size() == 0) {
            log.error("Baseline data for class %s (%d) not found. Continuing anyway, but data might be missing!", cls.getDtName(), clsId);
            return newEmptyState(cls);
        }
        s = newEmptyState(cls);
        final var baselineState = s;
        var stream = BitStream.createBitStream(raw);
        BiConsumer<FieldPath, StateMutation> onBaseline = mutationListener != null ? (fp, m) -> mutationListener.onSetupMutation(baselineState, fp, m) : null;
        fieldReader.readFields(stream, cls, baselineState, false, onBaseline);
        var remaining = stream.remaining();
        if (remaining < 0 || remaining > 7) {
            log.warn("Baseline for class %s (%d) has %d bits remaining after decode", cls.getDtName(), clsId, remaining);
        }
        baselineRegistry.setClassBaselineState(baselineIdx, s);
        return s;
    }

    /**
     * Sets a listener that is notified of every state mutation applied to entity and baseline
     * states (birth, setup and update), or {@code null} to remove it.
     */
    public void setMutationListener(MutationListener mutationListener) {
        this.mutationListener = mutationListener;
    }

    private EntityState newEmptyState(DTClass cls) {
        var s = context.newEntityState(cls);
        if (mutationListener != null) {
            mutationListener.onBirthEmpty(s, cls);
        }
        return s;
    }

    private EntityState copyState(EntityState src) {
        var s = src.copy();
        if (mutationListener != null) {
            mutationListener.onBirthCopy(s, src);
        }
        return s;
    }

    /**
     * Returns the entity at the given index. Inactive entities (see {@link Entity#isActive()}) are returned too.
     *
     * @return the entity, or {@code null} if the slot is empty
     */
    public Entity getByIndex(int index) {
        return entities.getEntity(index);
    }

    /**
     * Returns the entity for the given handle (index plus serial).
     *
     * @return the entity, or {@code null} if the slot is empty or holds an entity with a different
     * serial
     */
    public Entity getByHandle(int handle) {
        var e = getByIndex(engineType.indexForHandle(handle));
        return e == null || e.getHandle() != handle ? null : e;
    }

    /**
     * Returns a stream of every existing entity in ascending
     * entity-index order, including inactive ones (see
     * {@link Entity#isActive()}). Empty index slots are skipped; use
     * {@code stream().filter(Entity::isActive)} for only the entities
     * currently in view.
     *
     * <p>Callers express cardinality explicitly via stream terminal
     * operations: {@code stream().filter(p).findFirst()} for any
     * single match, {@code stream().filter(p).forEach(...)} for all
     * matches. There is intentionally no single-result convenience
     * method — a DT class can have many entities, so a
     * single-match shape would silently hide multiplicity.
     *
     * @return a stream of the entities currently in the table
     * @see #byDtName(String)
     */
    public Stream<Entity> stream() {
        return IntStream.range(0, entityCount)
                .mapToObj(this::getByIndex)
                .filter(Objects::nonNull);
    }

    /**
     * Predicate factory matching entities whose
     * {@code DTClass.getDtName()} equals {@code dtName} exactly
     * (case-sensitive). Intended for use with {@link #stream()}:
     * <pre>{@code
     * entities.stream().filter(Entities.byDtName("CDOTAGamerulesProxy"))
     *         .findFirst().ifPresent(...);
     * }</pre>
     *
     * @return a predicate that is true for entities of exactly that DT class
     */
    public static Predicate<Entity> byDtName(String dtName) {
        return e -> dtName.equals(e.getDtClass().getDtName());
    }

}
