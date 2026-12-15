# Diagnostics log

A development-only record of everything the plugin saw and did around loot and
the collection log. It exists so questions about game behaviour can be answered
from one play session's log, not a new in-game test per question.

- Active only in a dev client (`./gradlew runClient`, which enables assertions).
  A released build never writes it.
- One file per client start:
  `~/.runelite/runeprofile/diagnostics/session-<date>-<time>.txt`. A file is split
  at 25 MB and the 30 newest files are kept.
- `DiagnosticsProbe` is a passive observer: it changes no plugin behaviour.

Every line is `wall-clock  t=<game tick>  CATEGORY  message`. Lines written in
the same tick are in the order the client delivered the events, so the tick
number is how to line up a chat message with a script call and an inventory
change.

## Categories

| Category | Written by | What it says |
| --- | --- | --- |
| `SESSION`, `PROBE` | startup | Plugin version, Java, whether RuneLite's Loot Tracker and Chat Commands plugins are on |
| `STATE`, `REGION` | probe | Game state changes; region id and whether it is an instance, on change |
| `SNAPSHOT` | probe | 2, 10 and 50 ticks after login: world, account type, loot tracker and collection log settings, and every non-zero `COLLECTION*` / `*LOOTTRACKER*` varp and varbit. The three snapshots show which vars are sent at login and how late |
| `VAR` | probe | Every change to a `COLLECTION*`, `OPTION_COLLECTION*` or `*LOOTTRACKER*` var, with old and new value (item name added for the last-obtained item vars) |
| `VARWIN` | probe | Every other var change in a window from 3 ticks before to 6 ticks after a kill, a loot script, a reward interface or a new collection log item. For finding vars nobody knew about |
| `LTSCRIPT` | probe | Each call of the game's loot tracker scripts 7189 and 7191 to 7198, raw arguments plus resolved source and item names |
| `LOOT` | `ServerLootSubscriber`, `RewardContainerSubscriber` | A loot event as the plugin grouped it, and every reason one was not published |
| `RL-SERVER`, `RL-GROUND`, `RL-PLAYER`, `RL-LOOT` | probe | RuneLite's own `ServerNpcLoot`, `NpcLootReceived` (ground tiles), `PlayerLootReceived` and the Loot Tracker plugin's `LootReceived`, for comparison with `LOOT` |
| `NPCDEATH` | probe | Death of an npc the player was fighting. No `LTSCRIPT` after it means the loot feed did not cover that kill |
| `GROUND` | probe | Items that appeared on the ground this tick that are the player's own or within one tile |
| `INV`, `WORN`, `CONTAINER` | probe | What entered and left the inventory, the worn items and every other item container |
| `IFACE` | probe | Every interface opening and closing, with its name |
| `CHAT` | probe | Game, spam and message box chat lines (never player chat) |
| `CLICK` | probe | Every menu click other than walking |
| `CLOGSCRIPT`, `NOTIFY` | probe | Collection log interface scripts and the popup notification scripts, with arguments and the popup's two texts |
| `CLOGPAGE`, `CLOGINV` | probe | After a page is drawn: its header text, the three count varps and two personal best varps; and the page's obtained items with quantities |
| `CLOGTX` | `CollectionLogWidgetSubscriber` | A full transmit: every `id:qty:arg3` the server sent, then a summary with how long it took and how the obtained count compares with the `COLLECTION_COUNT` varp |
| `DRIFT` | `CollectionLogWidgetSubscriber` | After a transmit: every item whose quantity changed, or that was looted, since the previous transmit. `exact` means the loot seen matches the change; `gained-with-no-loot-seen`, `looted-but-log-did-not-move`, `loot-overcounts` and `loot-undercounts` are the ways counting from loot goes wrong. This is the accuracy measure for quantity tracking |
| `CLOGNEW` | `CollectionNotificationSubscriber` | A new item announced by chat or popup: the name, the id it resolved to, and what was done with it |
| `LASTITEM` | `CollectionLastItemSubscriber` | The last-obtained item varps: the list at login, each change, and what was or would have been credited |
| `CLOGDELTA` | `ClogQuantitySubscriber` | A quantity increase recorded from loot, or what would have been recorded with the feature off |
| `DROP` | `ValuableDropSubscriber` | A valuable drop with its value and threshold, near misses, and why a loot event was skipped |
| `PAYLOAD`, `SYNC` | `PlayerDataService`, plugin | What a sync sent for collection log items and how each number was resolved; start, duration and result of the request |
| `RECON` | probe | On logout and shutdown: new items seen by the notification path against the last-obtained varps, and which side missed what |
| `SUMMARY` | log | Running counters, every 15 minutes and on shutdown |

## Open questions and what answers them

Each needs nothing more than doing the activity once with the dev client running.

| Question | Do this | Read this |
| --- | --- | --- |
| Are the last-obtained item varps sent at login and updated live with the log closed? | Log in; later obtain any new collection log item | `LASTITEM settled`, then `LASTITEM changed` in the same tick as `CLOGNEW`. `RECON` shows disagreements |
| Does viewing another player's log overwrite those varps? | Open someone's log through a POH adventure log | `VAR` lines for `COLLECTION_OVERVIEW_LAST_ITEM*` and `COLLECTION_POH_HOST_BOOK_OPEN`, `LASTITEM ... viewing_another_log=true` |
| Is `COLLECTION_COUNT` current, and how late? | Obtain a new item | `VAR ... COLLECTION_COUNT` tick against the `CLOGNEW` tick; `CLOGTX done ... obtained_vs_count_varp` should be 0 |
| Do loot scripts 7194, 7196 and 7198 ever fire? | Wintertodt, Tempoross, Gauntlet, Barrows, a raid, a clue casket, a crystal chest, implings, a bird house | `LTSCRIPT 7194/7196/7198`, and whether an `IFACE`/`LOOT interface` line reports the same items (a double count if both were published) |
| Does every kill reach the loot feed? | Kill anything, including a kill that drops nothing | `NPCDEATH` followed by `LTSCRIPT 7192`; `RL-GROUND` shows what landed on the tile |
| Are stacked and noted drops reported in full? | Kill something with noted or stacked drops | `LTSCRIPT ... qty=` and `canonical=` against `GROUND` |
| Does one kill report twice through two sources? | Yama, or any boss with a second lootable | Two `LOOT` lines with different sources in the same tick |
| How accurate are loot-based quantities? | Open the log, play, open the log again | `DRIFT` lines and `DRIFT summary` after the second transmit |
| What is script 4100's third argument? | Open the log | `CLOGTX done ... arg3_values=` |
| Which sources only exist as an inventory change? | Any activity not covered above | `CLICK` and `CHAT`, then `INV`, with no `LTSCRIPT` and no `LOOT interface` |
| Is the loot feed really silent with the in-game setting off? | Turn off "Loot Tracker - Track loot" in the official client, then kill something | `SNAPSHOT ... loottracker_disabled=1`, `NPCDEATH` with no `LTSCRIPT`, `RL-GROUND` still present |
| What does a page header's count and personal best look like? | Click through log pages | `CLOGPAGE` |

`DRIFT` compares against the previous transmit in the same session, so the
first log open after starting the client only sets the baseline.

## Added for the second run

| Category | What it holds |
| --- | --- |
| `CONFIG` | With each login snapshot: the plugin settings and what the manifest offers (threshold, item ids, switches) |
| `LOOTGAP` | `runelite-only`: loot RuneLite reported with no loot script near it (a source the server feed does not cover). `kill-without-feed`: a kill of ours with no loot script in the next 10 ticks |
| `DROP eval` | One line per loot event from each source, with the most valuable item, so the released source and the server feed can be lined up even when nothing was valuable |
| `CLOGTX structure` | Unique ids, ids sent more than once, ids with differing quantities, and ids our bundled list does not know |
| `CLOGTX quantities` | Quantities shared by several items, which are probably caps |
| `CLOGTX arg3` | For each third-argument value, the one page all its items share |

Item lists mark collection log items with `[log]`, from the bundled list in
`src/main/resources/clog-items.tsv` (generated from the website's collection
log data). `DRIFT` lines carry `inv_gained` (how many entered the inventory
since the previous transmit) and the item's pages, and name the cases the game
is known for: `looted-at-cap`, `looted-but-log-stays-at-1`,
`looted-log-item-not-in-log`.

The popup animation scripts are counted, not written; reward containers are
written in full on every change; vars that change constantly are muted in
`VARWIN` after 40 lines.

## Shadow mode

By default the plugin runs in shadow mode (`ShadowMode.ACTIVE`): it sends what
the released plugin sends, at the same moments, and the new systems only write
to this log.

| System | Released behaviour that stays | What the new system logs instead of doing |
| --- | --- | --- |
| Valuable drops | Sent from RuneLite's loot tracker (`DROP SENT source=runelite ...`) | `DROP not sent (observed only) source=server-feed ...` for the same loot |
| Log quantities | Only full transmits and new-item notifications are sent | `CLOGDELTA observed ...` per loot event, `PAYLOAD as released ...` per sync, `DRIFT` per transmit |
| New-item chat line | Ignored unless chat is the only notification style on | `CLOGNEW ... outcome=not-stored-as-released(option=N)` |
| Last-obtained varps | Not used | `LASTITEM ... would credit` |
| Overlapping syncs | Allowed | `SYNC overlap` |
| Loot tracker setting off | No message | `WARN` line only |

Without the manifest's item ids, `CLOGDELTA` keeps every looted item and
`DRIFT` drops the ones the log never names (`looted_items_not_in_log`).

Start the client with `-Druneprofile.newSystemsLive=true` to let the new
systems act; the manifest switches still apply then.
