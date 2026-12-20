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
Keep `tick -> BitSet` for applied ticks that carried field 19. A packet looks up the set of its `delta_from` tick, copies it, applies the diff and stores the result under its own tick. Entries older than the smallest base still reachable are dropped: on each applied packet, drop ticks below its `delta_from`, and keep the deferral queue's bases (they are at or after `entitiesServerTick`, so never older than the current base). Alternative considered: one live set updated in place. Rejected: wrong when the base is older than the last applied tick, which happens in the replays the deferral exists for.

### Missing base set
If a delta packet's base tick has no stored set (base predates the first packet with field 19, or was dropped), the packet's diff is applied to an empty set and reconcile is skipped for that packet, logged at debug. A wrong reconcile deletes live entities, a skipped one only delays a deletion by a packet. In the measured replays the gap case did not occur.

### Reconcile runs after the update, before tick-end events
Reconcile is queued as deletions after the creates/updates of the packet, so listeners see deleted events in the same tick as the packet, like trailing-list deletions today. Only entities that are inactive after the packet can be affected (a transmitted entity is in bit0); no left event is needed for them.

### Trailing deletion list
`message.hasNonTransmittedEntities()` gates the deletion branch: present → skip `readDeletions`; absent → the existing `getIsDelta() && shouldHandleDeletions(stream)` path.

### Snapshots and seeking
The sets map belongs to `Entities` state: cleared on CLEAR in today's reset, and part of the `Entities` snapshot in `seek-snapshots`. A full packet starts from an empty set, matching the client, so full-packet seeks get the same reconcile as the client.

## Risks / Trade-offs

- [Reconcile semantics slightly off, e.g. the walk skips some entity range] → live entities deleted. Mitigation: valuehash/seekcheck on Dota #357 and CS2 #350 must show no change (0 reconcile deletes measured there); on Deadlock exactly the 63 known ghost entities disappear.
- [Base set missing] → reconcile skipped for one packet. Accepted.
- [Memory] one BitSet of a few hundred bytes per retained tick; the map stays small because it is trimmed per packet.
