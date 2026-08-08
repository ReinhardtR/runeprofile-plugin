# Loot tracking

How the plugin learns that the player received an item, and what it does with
that. Two features consume it: valuable drop activities, and collection log
quantities.

## Why this exists

The collection log only announces items obtained for the *first* time. A
duplicate of an already obtained item produces no chat message and no popup, so
the profile's stored quantity stayed stale until the player next opened their
log — and `!log` reported the stale number.

Valuable drops had a separate problem: they were driven by `LootReceived`, an
event only RuneLite's Loot Tracker plugin posts. Anyone who had that plugin
disabled was silently getting no valuable drop tracking at all.

## Sources

Loot reaches the plugin from two producers, both republishing the same internal
`ServerLootReceived` event so the consumers do not care which one fired.

### 1. The game's loot scripts — `ServerLootSubscriber`

The server calls one of four client scripts per looted item, all with the same
argument layout: `[1]` source, `[2]` event id, `[3]` item id, `[4]` quantity.
Items sharing an event id are one loot event, so they are grouped and flushed
when the event id changes or the tick ends.

| Script | Source | Reality |
| --- | --- | --- |
| 7192 | npc | Fires. This is what RuneLite exposes as `ServerNpcLoot` |
| 7194 | loc | Never observed firing |
| 7196 | obj | Never observed firing |
| 7198 | event | Never observed firing |

All four are hooked, but **in practice this is npc loot only**. A Theatre of
Blood chest produced no script call at all during testing, which matches
RuneLite's own loot tracker: it reads raid chests from their interfaces and uses
the server feed exclusively for npcs. No plugin on GitHub consumes 7194/7196/7198.

Two properties worth knowing:

- It fires when loot is *attributed* to the player, not when it is picked up, so
  it covers drops that were never collected — which is also how the collection
  log credits npc drops.
- It depends on the in-game **Loot Tracker – Track loot** setting. With that off
  the server sends nothing, and the player is told once per session. The setting
  is only reachable from the official client or mobile
  ([runelite#19001](https://github.com/runelite/runelite/issues/19001)).

Player kills never appear here; that loot only ever arrives as
`PlayerLootReceived`, which nothing in this plugin subscribes to.

### 2. Reward interfaces — `RewardContainerSubscriber`

Raids, Barrows, clue caskets and similar chests put their loot in a dedicated
item container. The container **is** the loot, so it is read directly on
`WidgetLoaded`: no inventory diffing, and none of the misattribution that comes
with it (see "The diff problem" below).

Covered: Barrows, Chambers of Xeric, Theatre of Blood, Tombs of Amascut, Lunar
Chest, Fortis Colosseum, Fishing Trawler, Drift Net, Kingdom of Miscellania, and
clue caskets.

Clue rewards share Barrows' container, so that container is only read when a
clue completion message was seen; Barrows comes through its own interface.

Raid chests can be reopened on the same loot, so those are read once per
instance — the flag resets when the player crosses an instance boundary.

### Deliberately excluded: wilderness loot keys

A loot key chest hands over what the player you killed was carrying. The
collection log does not credit it and it is not the player's own drop, so
`InterfaceID.WILDY_LOOT_CHEST` is absent from the reward container list and
`ServerLootSubscriber` discards anything reported while that interface is open.

Note this is a behaviour change: the old `LootReceived` path recorded loot key
contents as valuable drops.

## Consumers

### Valuable drops

Unchanged in substance — manifest value overrides, threshold, one activity per
unit of quantity — but fed from the sources above rather than `LootReceived`, so
it no longer depends on another plugin being enabled.

### Collection log quantities

Looted items that the collection log tracks accumulate as **deltas**: relative
increases, sent with the next sync. The manifest carries the collection log item
ids used to filter, and a kill switch.

Counts are per item across the whole log, not per page — an item obtained from
one source shows the same count on every page listing it — so `item id ->
quantity` is exact rather than a flattening.

The server applies a delta as arithmetic against the stored row:

```sql
UPDATE items SET quantity = quantity + $d
WHERE account_id = $1 AND id IN (...) AND quantity > 0
```

`quantity > 0` is the safety story. Loot proves an item was received, not that
the collection log credited it, so a delta may only ever increment an item
already known to be obtained. It cannot create a row, cannot drive a count to
zero, and cannot re-trigger a new-item activity — those need an old quantity of
zero. Being wrong is limited to an inflated count on an item the player already
had, which the next full transmit corrects.

Per-item counts have a server-side cap that varies by item (65,535 for Zulrah's
scales, 250 for bracelets of ethereum). The cap is not in the game cache, so
deltas can push a stored count above it; every authoritative number is already
capped, so only local arithmetic drifts, and a transmit corrects it.

## Resolving what to send

The plugin holds two different kinds of fact about an item, and they cannot be
sent together for the same item without double counting:

- a **count**, either from a full collection log transmit (a real number, taken
  at a moment in time) or from the log announcing a new item (which carries no
  number)
- an **increase**, from loot

`PlayerDataService.collectItems` resolves them when the payload is built:

| Known about the item | Pending delta | Sent |
| --- | --- | --- |
| transmit says 5 | +1 | `items: 6` — the drop happened after that count was taken |
| the log announced it as new | +3 | `items: 3` — the looted amount *is* the amount obtained |
| the log announced it as new | none | `items: 1` — shop purchase, quest reward |
| nothing | +1 | `itemDeltas: 1` — the server adds it to the stored row |

Two details this depends on:

- A fold writes back into the stored counts, not just the outgoing payload.
  Otherwise a successful sync cannot clear what it sent (matching is by value)
  and the next delta folds onto a stale count, losing a drop.
- A full transmit discards pending deltas outright: it reports an authoritative
  quantity for everything, so anything pending is either already included or
  would double count.

Deltas leave the pending map when the payload is built and are restored on
failure, so a sync starting while another is in flight cannot send them twice.

## The diff problem

`LootReceived` is not used any more, but its failure mode explains why the
reward containers are read directly, and it will matter again if the remaining
chat-triggered sources are ever added.

RuneLite's loot tracker snapshots the inventory when a trigger fires, then
diffs it against the inventory after the next change:

```java
final Multiset<Integer> diff = Multisets.difference(currentInventory, inventorySnapshot);
```

Anything that arrives in the inventory during that window is attributed as loot.
Equipping a weapon returns the previous one — for a two-hander, weapon *and*
shield — so a gear swap while opening a bird nest is recorded as nest loot.
Picking items up, withdrawing, and unequipping all land the same way.

Sources with a container are immune, which is why they are read directly.

## Not covered

Sources with neither a loot script nor a container: Wintertodt supply crates,
Tempoross reward pool, Guardians of the Rift, herbiboar, bird nests, shade
chests, H.A.M. chests, and item-opened containers like the Forgotten lockbox
(the Yama oathplate source). These only exist as an inventory diff.

If they are added, the intended safeguards are:

1. **Page allowlist** — only credit items on the collection log page belonging to
   that source. A lockbox can then only ever credit Yama's eleven items, so an
   unequipped Twisted bow is rejected because it is not on the page, rather than
   because the swap was detected. The mapping is small (~20 sources, one page
   name each) and can only reject credits, never create them.
2. **Equipment filter** — subtract anything that just left the worn container.
3. **Trigger consumed** — the opened item must appear in the removed diff.
4. **Same-tick window** only.

Given a wrong clog delta self-heals and a wrong valuable drop is a permanent
Discord message, these sources should feed collection log quantities first and
valuable drops only once the telemetry looks clean.

## Diagnostics

A development-only log at `.runelite/runeprofile/diagnostics.txt`, active only
when assertions are enabled (`DevMode`), so it cannot ship switched on. One line
per loot event rather than per item, counters for anything repetitive, a rolled
up summary every 30 minutes and on shutdown, 1 MB rotation.

```
23:07:52  LOOT     npc "Zulrah"  12934 Zulrah's scales x299
23:07:52  CLOG     +1 12921 Tanzanite fang (pending items=1)
23:07:55  DROP     12921 Tanzanite fang x1 value=2841000
23:07:58  SYNC     ok (server-loot) items=0 deltas=1
23:34:11  SUMMARY  (periodic) clog.items_recorded=4 loot.npc=61 sync.ok=3
```

`CLOGTX` lines carry the collection log transmit's third script argument, which
the game's own transmit script never reads — logged in case the server sends the
per-item cap there.
