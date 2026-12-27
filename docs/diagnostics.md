# Diagnostics log

A development-only record of what the loot and collection log tracking saw and
did, for checking a play session against the profile.

- Active only in a dev client (`./gradlew runClient`, or
  `java -ea -jar runeprofile-<version>-all.jar` from `./gradlew shadowJar`).
  Assertions are what turn it on, so a released build never writes it.
- One file per client start:
  `~/.runelite/runeprofile/diagnostics/session-<date>-<time>.txt`. A file is split
  at 25 MB and the 30 newest files are kept.

Every line is `wall-clock  t=<game tick>  CATEGORY  message`.

| Category | Written by | What it says |
| --- | --- | --- |
| `SESSION` | startup | Plugin version, Java, OS |
| `LOOT` | `ServerLootSubscriber`, `RewardContainerSubscriber`, `LootTrackerFallbackSubscriber` | Each loot event: the feed's, a reward chest's (or why a reopened chest was skipped), and each Loot Tracker event with whether it was passed on |
| `CLOGDELTA` | `ClogQuantitySubscriber` | A looted log item, the increase recorded, and what is pending |
| `LASTITEM` | `CollectionLastItemSubscriber` | The last-obtained list at login, each change, and each item credited as new |
| `PET` | `PetDropSubscriber` | Pet messages as the game printed them, and which pet was counted or why not |
| `DROP` | `ValuableDropSubscriber` | A valuable drop sent, with value and threshold |
| `PAYLOAD`, `SYNC` | `PlayerDataService`, plugin | What a sync sent (items, increases), its result and duration |
| `CLOGTX` | `CollectionLogWidgetSubscriber` | A full log read: requested, then its obtained count against the count varp, pending increases, and items the manifest does not list |
| `DRIFT` | `CollectionLogWidgetSubscriber` | After a full log read: every item whose count differs from what this session synced plus the increases since. This is the accuracy check |
| `WARN` | `ServerLootSubscriber` | The in-game loot tracker setting is off |
| `SUMMARY` | log | Running counters, every 15 minutes and on shutdown |

To check a session: play, then open the collection log. `DRIFT` should report no
differences for items looted since the previous sync.
