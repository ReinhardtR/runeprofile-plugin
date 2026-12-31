# Loot tracking

How the plugin learns that the player received an item, and what it does with
that. Two features consume it: valuable drop activities, and collection log
quantities. New collection log items come from the game's own "last obtained"
list, described further down.

## Why this exists

The collection log only announces items obtained for the *first* time. A
duplicate of an already obtained item produces no chat message and no popup, so
the profile's stored quantity stayed stale until the player next opened their
log — and `!log` reported the stale number.

Valuable drops were driven only by `LootReceived`, RuneLite's Loot Tracker
event, which reported reopened raid chests twice and nothing at all with that
plugin disabled.

## Sources

Three producers publish the same internal `ServerLootReceived` event, so the
consumers do not care which one fired. Each source has exactly one producer.

### 1. The game's loot scripts — `ServerLootSubscriber`

The server calls one of four client scripts per looted item, all with the same
argument layout: `[1]` source, `[2]` event id, `[3]` item id, `[4]` quantity.
Items sharing an event id are one loot event, grouped and flushed when the event
id changes or the tick ends.

| Script | Source | Reality |
| --- | --- | --- |
| 7192 | npc | Fires for kills, pickpockets and impling catches. RuneLite's `ServerNpcLoot` |
| 7194 | loc | Never observed firing |
| 7196 | obj | Never observed firing |
| 7198 | event | Never observed firing |

Only npc loot is published. The other three are written to the diagnostics log:
several of their sources also have a reward interface and would count twice.

- It fires when loot is *attributed* to the player, not when it is picked up,
  which is also when the collection log credits npc drops.
- It depends on the in-game **Loot Tracker – Track loot** setting. With that off
  the server sends nothing, and the player is told once per session. The setting
  is only reachable from the official client or mobile
  ([runelite#19001](https://github.com/runelite/runelite/issues/19001)).

### 2. Reward interfaces — `RewardContainerSubscriber`

Raids, Barrows, clue caskets and similar chests put their loot in a dedicated
item container. The container **is** the loot, so it is read on `WidgetLoaded`:
no inventory diffing.

Covered: Barrows, Chambers of Xeric, Theatre of Blood, Tombs of Amascut, the
Fractured Archive, Lunar Chest, Fortis Colosseum, Fishing Trawler, Drift Net,
Kingdom of Miscellania, and clue caskets. Clue rewards share Barrows' container,
so it is only read right after the game's own clue completion message.

Raid chests can be reopened on the same loot, also from outside the raid: what is
left in the Fractured Archive chest waits in the Loot Wheelbarrow in the lobby.
RuneLite's Loot Tracker forgets a chest was looted once the player leaves the
instance and reports that loot twice. `UnclaimedChestLoot` compares the contents
with what was last read, until the container has been emptied or a chest is
opened inside a newly entered instance (another raid, possibly with the same
unique). What was read is forgotten when the client closes or another
account or a seasonal world is played, so loot still unclaimed then counts again.

### 3. RuneLite's Loot Tracker — `LootTrackerFallbackSubscriber`

Everything the two above do not cover: Wintertodt, Tempoross, Guardians of the
Rift, Herbiboar, caskets, seed packs and so on. These only exist as the Loot
Tracker's chat and inventory rules, as in earlier versions, and need that plugin
enabled. Skipped, because another producer has them: npc kills and pickpockets
(from the game's feed), player kills, the chests in 2 by their Loot Tracker event
names, and wilderness loot keys. The Loot Tracker reads pickpockets from the
inventory, so those are taken from it when the feed is turned off in-game.

Inventory diffing can misattribute: anything that lands in the inventory in the
same tick counts as loot. A gear swap was seen doing this while searching bird
nests, so this loot is held until the end of the tick, when the worn items have
updated too, and what left the equipment is taken out. Other items, such as one
picked up from the ground in that tick, can still slip through; the server cap
and the next full log read bound that for quantities.

### Deliberately excluded: wilderness loot keys

A loot key chest hands over what the player you killed was carrying. The
collection log does not credit it and it is not the player's own drop, so it is
in no reward container list, `ServerLootSubscriber` discards anything reported
while that interface is open, and the fallback skips the Loot Tracker's "Loot
Chest". Earlier versions recorded loot key contents as valuable drops.

## Valuable drops

Manifest value overrides, threshold per item (not per stack), one activity per
unit of quantity, fed from the sources above.

`ValuableDropSender` sends the drops of one loot event in one request. When that
fails it tries again after 5 and 30 seconds, then 2, 10 and 30 minutes, unless
the server turned it down. Each request has an id that stays the same, and the
server stores and posts the drops of an id once, so a request that did arrive
does no harm. Drops still waiting are dropped when the client closes, or when
tracking is turned off.

## Collection log quantities

Looted items the collection log tracks (the manifest's `collectionLogItemIds`;
an older manifest without them turns this off) are kept as **increases** and
sent with a sync. Counts are per item across the whole log, not per page, so
`item id -> quantity` is exact.

The server adds an increase only to an item it already has as obtained, so loot
can never create an item, and it stops at the item's cap (250 for most items,
65,535 for a measured few, 1 for items the log counts once). Being wrong is
limited to a count on an item the player already had, which the next full log
read corrects.

### Resolving what to send — `CollectionLogItems`

| Known about the item | Looted | Sent |
| --- | --- | --- |
| a full log read says 5, not synced yet | 1 | `items: 5`, then `itemDeltas: 1` with the next sync |
| a full log read says 5, as synced before | 1 | `itemDeltas: 1` |
| the game listed it as new | 3 | `items: 3`, the looted amount is the amount obtained |
| the game listed it as new | nothing | `items: 1` (shop, quest, an obtain with no loot event) |
| listed as new and synced, then its chest opened | 1 | nothing: it is the same drop |
| nothing | 1 | `itemDeltas: 1` |

A drop after a log read is never added to the count that was read: the server
only stops at the cap and posts duplicate pets for increases. It ignores an
increase sent beside a count for the same item, hence the next sync.

The fifth row covers a raid crediting its unique before the chest is opened.
The first loot of a newly listed item is treated as that drop, and only what it
holds beyond the synced quantity counts: within 30 minutes for a chest or a Loot
Tracker event, within 10 seconds for anything else, so a kill shortly after a
shop or quest obtain still counts as a duplicate. Items listed while the plugin
was not running expect no loot.

A full log read's counts apply when the read finishes, together with dropping
the increases that were pending for an item when the game sent it. Items that
are still being read wait for the next sync, and loot in the same tick as an
item's count was sent is taken to be in it. Increases
leave the pending pile when a payload is built and go back on failure, except for
items a log read replaced meanwhile, and none after an account switch.

When a sync was sent but its answer never came, or an error came from something
other than the API itself, the server may have applied it.
Counts are sent again, which is harmless. Increases are not: a duplicate missing
until the next full log read is better than one counted twice. For the same
reason OkHttp may not send a sync again by itself, which it otherwise does when
the connection breaks before the answer.

### When it syncs — `AutoSyncScheduler`

- A new item syncs about 3 seconds later, and so does a new player name
  (`RsnChangeSubscriber`), at most three times per login or world hop.
- Increases wait for 3 minutes without new ones, at most 10 minutes from the
  first, so a kill streak is one request. Any earlier sync carries them. After a
  failed sync, new items and increases are retried on the same timer, at most
  twice in a row; after that they wait for the next sync of any kind. What a
  successful sync left behind goes on the same timer, such as the part of an
  increase above 1,000, the most the server applies to one item per sync.
- Increases survive a logout and are sent after the next login. They are dropped
  when the client switches to another account or to a seasonal world, and lost
  when the client or plugin is closed before they were sent. The next full log read corrects those counts.
- After a login or world hop, a sync waits about 8 ticks for the game to send the
  player's data (`LoginLoading`).

## New items from the last-obtained varps

`CollectionLastItemSubscriber` reads the twelve "last obtained" item varps
(`COLLECTION_OVERVIEW_LAST_ITEM0..11`, each with the day it was obtained) the
game keeps for the collection log overview. They carry the item id, change in
the same tick the item is credited, and caught every new item in four test
sessions, including ones with no loot event (Rummage Skeleton, barbarian
spirits). Items obtained while the plugin was not running are found at the next
login against a per-profile baseline, which is only saved once the new items in
it were synced. A seasonal world has its own list and baseline, so the list is
read afresh after a hop to or from one.

The chat message and popup are no longer read: they carry a name, and names are
ambiguous (Ancient page, Graceful pieces, Medallion fragment) or arrive with
colour tags.

Nothing is read while another player's log is open through a POH adventure log,
and more than six new entries at once is treated as the list being replaced
rather than as drops. The game updates the list by pushing new items in front
and dropping the oldest; anything else (a world hop briefly zeroes the varps, a
list arriving in parts) credits nothing, and a list shorter than the last one is
not remembered, so the rest arriving later does not look new.

## Duplicate pets — `PetDropSubscriber`

Pets have never been seen in the game's loot feed, and a duplicate is not announced by
the log. The game only prints "You have a funny feeling like you would have been
followed...", without saying which pet, so `PetDropDetector` waits up to five
ticks for something that names it, the way Dink does:

1. the pet itself in loot from the Loot Tracker, as when it lands in the backpack
   because another pet is out. Loot counts leave pets out, or it would count twice;
2. "Untradeable drop: X", which needs the game setting **Untradeable loot
   notifications**, or the log's own new item message;
3. the clan broadcast, if it carries the player's own name;
4. failing those, the boss whose loot came within a tick of the message, if only
   one pet fits. Skilling and raid pets have no such fallback.

The pet is then an increase of 1 and syncs after about 3 seconds. The server
turns that into the pet activity. A pet that nothing named is not sent; the next
full log read corrects the count, without an activity.

First pets are left to the last-obtained list. A pet that was lost and obtained
again prints the first-pet message but is not listed as new, so it counts as an
increase too.

Names, item ids and bosses come from the manifest's `pets`; an older manifest
without them turns this off.

## Reading the full log

Opening the collection log requests one full transmit (the Search op, the one
`Client.menuAction` use the Plugin Hub allows), once per open: switching tabs
reruns the setup script but does not request another. A read only triggers a
sync when it differs from what this session already synced.

## Diagnostics

A development-only log, one file per client start under
`.runelite/runeprofile/diagnostics/`. See [diagnostics.md](diagnostics.md).
