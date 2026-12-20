## Context

See proposal.md. Client behaviour (high confidence, from the decompile of `libengine2.so`, sub_4c0880 and the reconcile walk; moderate confidence that the walk covers all live entities): each client frame has bit0 (transmitted) and bit1 (non-transmitted). Field 19 updates bit1 as a diff on the base frame's bit1; a full packet starts empty. Reconcile then deletes every client entity in neither bit0 nor bit1. With field 19 present, the trailing deletion list in `entity_data` is skipped.

Clarity keeps one live entity state and applies packets in base order (deferral: a packet waits until `entitiesServerTick >= delta_from`). The base of a packet can be older than the last applied tick in console/relay replays, so the base set is not always the latest set.

Measured (session scratchpad probes, 2026-12-20): simulating reconcile on linear playback finds 63 distinct ghost entities on Deadlock #351 and 0 on Dota #357 and CS2 #350. Field 23 (`outofpvs_entity_updates`) has 0 records in all three.

## Goals / Non-Goals

**Goals:**
- Same entity set as the client after each packet in replays with field 19.
- No behaviour change for replays without field 19.

**Non-Goals:**
- Field 23 (`outofpvs_entity_updates`): no data to test against.
- Field 13 (`serialized_entities`): consumer in the client unknown.

## Decisions

### Per-tick sets in a small sorted map
Keep `tick -> BitSet` (fastutil `Int2ObjectAVLTreeMap`) for applied ticks that carried field 19. BitSets are recycled through a small pool instead of being allocated per packet. Eviction happens before the new set is stored, so the set of the current tick is never evicted (and returned to the pool) while it is still in use; a set replaced under the same tick goes back to the pool. A packet looks up the set of its `delta_from` tick, copies it, applies the diff and stores the result under its own tick. A non-delta packet starts from an empty set and drops all older sets. Otherwise the most recent 64 ticks are retained and the oldest beyond that are dropped. Trimming by `delta_from` was rejected: `delta_from` is not monotonic in relay/console replays, and a batch of deferred messages runs in tick order, so a later packet may reference a base older than the current one. Sets are at most ~2 KB, so 64 of them are cheap. Alternative considered: one live set updated in place. Rejected: wrong when the base is older than the last applied tick, which happens in the replays the deferral exists for.

### Missing base set
If a delta packet's base tick has no stored set (base predates the first packet with field 19, or fell out of the retention window), the set of that tick is unknown: nothing is stored for it and reconcile is skipped for that packet, logged at debug. Descendants of an unknown tick find no base either and are unknown too, until a non-delta packet starts a fresh set. Applying the diff to an empty set instead would give descendants a non-null but incomplete set and make reconcile delete live entities. A wrong reconcile deletes live entities, a skipped one only delays a deletion. In the measured replays the gap case did not occur.

### Reconcile runs after the update, before tick-end events
Reconcile runs after the packet's queued creates/updates have been executed and deletes directly, before `evUpdatesCompleted`, so listeners see deleted events in the same tick as the packet, like trailing-list deletions today. Only entities that are inactive after the packet can be affected (an active entity is in bit0). An entity that leaves the PVS in the same packet and is not protected gets its left event from the packet and then a deleted event, as with trailing-list deletions.

### Inactive-entity bitset instead of a walk
`Entities` keeps a bitset of the indices of existing inactive entities, maintained in leave (set) and enter, recreate, delete and reset CLEAR (clear); creation always ends in enter. Reconcile iterates only these indices. A walk over all entity slots per packet cost +30–70 % parse time (Dota #357, CS2 #350, Deadlock #351, every packet carries field 19); with the bitset the remaining cost is about 1–2 % (interleaved before/after runs on a loaded machine). An event-driven check of only the entities whose state changed was considered: it needs the invariant that the base is the last applied set, so it would need a second, full path for older bases.

### Trailing deletion list
`message.hasNonTransmittedEntities()` gates the deletion branch: present → skip `readDeletions`; absent → the existing `getIsDelta() && shouldHandleDeletions(stream)` path.

### Snapshots and seeking
The sets map belongs to `Entities` state: cleared on CLEAR in today's reset, and part of the `Entities` snapshot in `seek-snapshots`. A full packet starts from an empty set, matching the client, so full-packet seeks get the same reconcile as the client. After a seek the chain restarts from the injected full packet's set; this requires the first following delta's `delta_from` to equal the full packet's tick exactly. Measured on 44 Deadlock and 51 CS2 seeks it always does (0 unknown packets after any seek). If a replay ever breaks this, reconcile stays off (unknown) until the next full packet or seek; a fallback that lets the full packet's set serve as base for any earlier `delta_from` was not built.

## Risks / Trade-offs

- [Reconcile semantics slightly off, e.g. the walk skips some entity range] → live entities deleted. Mitigation: valuehash/seekcheck on Dota #357 and CS2 #350 must show no change (0 reconcile deletes measured there); on Deadlock only the known ghost classes (`CCitadel_Bounce_Pad`, `CCitadel_GuidedArrow_OwlModel`) get additional deletions.
- [Base set missing] → reconcile skipped for one packet. Accepted.
- [Memory] one BitSet of a few hundred bytes per retained tick; the map is capped at 64 entries.
