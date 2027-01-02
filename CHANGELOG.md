# Changelog

## 1.0.19 — fixes from a full review

- A shop trades only at the price on the player's screen; after an edit everyone who has the shop open gets the new
  prices at once, and a click made on old ones says "Listing changed".
- A database transaction that ends without a commit is rolled back, whatever went wrong inside it.
- Shop stock of an item whose mod was removed is no longer lost when the listing or the shop is removed: it is kept for
  the owner, and `/eco expired <player> restore` mails it once the mod is back. Such a listing can't be bought, and one
  with damaged data no longer keeps the whole shop from opening.
- Shop blocks are in the tags `create:non_breakable`, `create:non_movable` and `c:relocation_not_supported`.
- New config key `auction.maxListingItemBytes` (65536; 1024-262144): larger items can't be auctioned. The
  market list has a total size limit too.
- Raising your own auction bid, or buying out an auction you lead, needs only the difference in your wallet.
- Clicking the purse panel or a toast's close button no longer drops the stack on the cursor.
- Opening the auction house twice in a row no longer leaves a window that ignores every click, and the server says so
  when the auction house isn't open any more.
- BID is off while the typed bid is too low (it was raised to the minimum without asking). The listing form stops at
  3456 items per operation like the server, and the auction's item picker no longer counts worn armor and the off-hand.
- A failing listener or mail extra handler of another mod is logged and skipped. `/eco take` reports success once the
  coins are taken even if its log line fails. `/ah bonus_listing_limit` answers show their numbers.
- No packet change: a 1.0.18 client works with a 1.0.19 server and the other way round. The last three screen fixes need
  the new client.

## 1.0.18 — sales history for shop owners, old transactions deleted

- **The first start deletes transactions older than 40 days, for good.** Copy `economy_ld.db` first (server stopped).
  New config key `history.keepDays` (40; 7–3650, 0 = keep everything; a wrong value logs an error and deletes nothing); the pass runs at server start and once a day,
  in batches, and logs how many rows went. It covers `transactions` and the new `shop_sales` only: balances, auctions,
  mail, daily sell counts and payment ids stay.
- **SALES** button in a player shop's sidebar, for its owner: the newest 100 trades (time, item, count, player, coins)
  and what the shop earned and paid out over the last 7 days. New table `shop_sales`, written with each trade; trades
  from before 1.0.18 aren't in it, since the old log has neither the item nor the shop.
- A 1.0.17 client works with a 1.0.18 server, and the other way round; the SALES button shows only when both have it.

## 1.0.17 — admin shop header

- An admin shop's header said PLAYER SHOP; it now says SERVER SHOP (Ukrainian: КРАМНИЦЯ СЕРВЕРА).
- An empty shop only tells people who can manage it how to add a listing; visitors just see "No listings yet".
- Client only. A 1.0.16 client or server works with a 1.0.17 one.

## 1.0.16 — payment ids: a retried payment is booked once (Duels_LD M-6)

- New API for mods that retry a payment when they can't tell whether it went through (LeDok 2026-12-24):
  `EconomyManager.give(uuid, name, amount, type, note, paymentId)` and `take(…, paymentId)` return a
  `PaymentResult` (`APPLIED`, `ALREADY_APPLIED`, `INSUFFICIENT_FUNDS`, `CONFLICT`); `EconomyMail.send(draft, paymentId)`
  returns a `MailSendResult`; `EconomyManager.findPayment(paymentId)` looks an id up (`isPaymentApplied(paymentId)` for a plain yes/no). The balance change, its
  `transactions` row and the id (or the mail and the id) are written in one database transaction, so a repeat changes
  nothing. A take refused for short funds records nothing. Ids are 1–128 characters, one id space for all three, kept
  forever in the new table `payment_ids`.
- The calls without an id are unchanged. Server only (no packet or client change).

## 1.0.15 — fee line wraps

- The listing fee line in the auction's new-listing window wraps to the window's width instead of running past its
  right edge (found on TEST at 1920×1080 with 1.0.14's longer text, English and Ukrainian). Client only.

## 1.0.14 — the audit's open decisions (LeDok 2026-12-24)

No packet change, so a 1.0.13 client still works with a 1.0.14 server, but update the pack too: the new texts (the
`/eco expired` lines, the restored mail's title) are in the client's language files, and the listing dialog shows
the new fee only on 1.0.14.

- **Expired mail items are kept for a restore** (M1). Mail to named players still loses its unclaimed items when it
  expires, but a copy of each item (as stored, so even an item whose mod is gone survives) goes into a new table,
  `expired_mail_items`, and the server log has one line per mail: who, how many stacks, and the restore command.
  - `/eco expired <player>` lists the newest 20 items not mailed back yet.
  - `/eco expired <player> restore` mails them all back, one *Items from expired mail* mail per expired mail, and marks
    them restored. New permission `economy_ld.admin.expired` (op 2).
- **SQLite WAL on one connection** (M2). The database opens once and stays open until the server stops, in WAL mode
  with `synchronous=NORMAL` and a 5 s busy timeout, instead of a new connection per query. A clean stop folds
  `economy_ld.db-wal` back into the `.db`; a copy taken while the server runs needs the `-wal` and `-shm` files too.
- **Listing fee on the higher of start price and buyout** (L11). A start of 1 with a high buyout now pays the fee
  on the buyout. The listing dialog shows the same number.
- Shop caps stay at 48 listings per shop and 16 KB per listing (M5, confirmed).

## 1.0.13 — gear level badge in the shop and auction (suggestion #75)

- With Eden_LD installed, gear in the shop and auction screens shows Eden_LD's level badge ("Lv. N" in the gear tier's
  color, bottom-left of the icon), as it does in inventory slots: shop listings, shop item cards, the inventory pickers
  for listing and restocking, auction rows and auction item cards. The badge is Eden_LD's own, looked up by name once:
  its client API `EdenGearLevelBadgeApi.draw` (Eden_LD 1.3.182+), else `GearLevelBadge.draw` (1.3.134+). So its level,
  colors and the player's on/off setting (Eden_LD Settings → Appearance) apply. Without Eden_LD, or with an older one, nothing changes.
- Client only; no packet, config or database change.

## 1.0.12 — audit Low fixes

Client and server must update together: the shop menu now carries its shop id when it opens.

- **Shops** (L1, L2, L12, L15):
  - Admin-shop and owner management rights are checked on every action, not only when the menu opens.
  - RESTOCK and TAKE on an admin shop are refused with a toast.
  - Bulk buys, TAKE, returned stock and refunds put what fits in the inventory and mail the rest instead of
    dropping it.
  - A new shop screen no longer shows the previous shop's listings first.
  - Restock "All" counts only the 36 main slots.
- **Auction house** (L10, L11, L15):
  - `/ah cancel <id>` needs 4+ characters, matches only the caller's own auctions (any for staff) and refuses an
    ambiguous id; the permission is checked before the database work (also for the GUI cancel).
  - A bid at or above the buyout price is a buyout at the buyout price.
  - Outbid, refunded and sold notices use the bidder and amounts read inside the transaction.
  - Open auction screens are updated when auctions expire.
  - The listing fee is unchanged (still on the start price; changed in 1.0.14).
- **Shutdown** (L3): from SERVER_STOPPING new economy actions are refused with a toast, and the server waits up
  to 15 s, while players are still online, for queued database work and its follow-ups (item hand-outs, refunds,
  mail) to finish. Those follow-ups now run on the server thread: once the server is stopping, `server.execute`
  runs a task inline on the calling thread, so every hop back from the database goes through
  `EconomyManager.onServer`, which queues it for the drain. A broken config in single player falls back to
  defaults with an error instead of crashing the game.
- **Mail delivery** (L4): `deliverCurrency` / `deliverItem` return a future that fails when the mail isn't
  stored, so the coin-return and FTB Quests fallbacks run.
- **Unreadable items** (L5): a mail or expired auction holding an item that no longer decodes stays unclaimed or
  unsettled and is logged; coins don't move without it. One bad row no longer breaks a mailbox or the expiry pass.
- **Names** (L6): a name taken by a new player is released from the old wallet; lookups are case-insensitive
  through a new index.
- **LuckPerms** (L7): permission checks use the player's contexts, so `server=` / `world=` nodes apply.
- **Wallet cap** (L8, partly): `/eco give` and `/eco set` refuse amounts over 10^15 instead of clamping; the
  logged give records the amount actually credited.
- **Config** (L9): a malformed `economy_ld.json` stops the server at startup with the file and error named;
  `/eco reload` keeps the running config and shows the error.
- **Mail queries** (L13): driven by the player's own rows (new index), not a walk over all unexpired mail.
- **Single player** (L14): a relative `sqlite.file` is resolved against the world folder; dedicated servers are
  unchanged.
- **Client** (L15, L16): the auction and money bag screens close on the bound inventory key, not E; the purse
  caches its text and resets on disconnect; client packet receivers moved under `client/`; unused
  `CountdownCell` removed; the FTB Quests integration is guarded against a missing or incompatible FTB Quests.

## 1.0.11 — audit Medium fixes

- **Expired mail pays its unclaimed coins to the wallet** (audit M1). Mail to named players that expires with
  unclaimed coins now credits them to each recipient (transaction `MAIL_EXPIRED`, note `mail:<id>`) before the
  mail is deleted. Auction payouts and offline `/pay` no longer vanish after 7 days. Unclaimed *items* are still
  deleted with the mail; mail to all players is unchanged.
- **Rate limits and cheaper reads** (audit M2): each player may run one shop, one auction and one purse or money
  bag action per 100 ms; faster packets are dropped. Reading a balance no longer writes to the database unless
  the player's name changed.
- **Market updates only to viewers** (audit M3): an auction action resends the market only to players who have
  the auction house open, reading their balances without writes; the viewer list is read on the server thread.
  The client reports closing the screen (new `auction_closed` packet); older clients stay listed until they leave.
- **`accessMode` is enforced on auction actions** (audit M4): place, bid, buyout and cancel are accepted only from
  a player who has the auction house open. In `block` mode, without `economy_ld.auction.remote`, they must stay
  within 8 blocks of the Auction Block they opened it from.
- **Shop size limits** (audit M5): `shop.maxListingsPerShop` (48) and `shop.maxListingItemBytes` (16384) keep a
  shop's listing sync under the network limit, so a shop can no longer disconnect its visitors.
- **A placed shop block is always a new shop** (audit M6): block-entity data carried by the item no longer brings
  an existing shop's id (and with it that shop) along, and only operators may place shop items with such data.

## 1.0.10 — audit fixes C1 and H1 (shops)

- **A sale into a listing with no shop behind it is refused** (audit C1). Before, a listing whose shop row was gone
  — an open menu outliving its broken shop, or a shop block restored by a copy tool — paid the seller with money
  debited from no one. Now:
  - `sellItem` refuses when the listing's shop row is missing, and when a player shop has no owner;
  - `addListing` and `restockListing` refuse a shop that doesn't exist;
  - every database connection turns SQLite's foreign keys on, so no new orphan listing can be written (rows already
    orphaned are left alone and can still be updated or deleted);
  - a shop menu closes on the server once its block is gone or holds another shop;
  - opening or placing a shop block re-creates its row if it went missing.
- **Shop sell and restock only take items from the player who is still there** (audit H1). After the asynchronous
  listing lookup, the items were taken from the player object captured when the packet arrived. If the player had
  logged out (inventory already saved) or respawned in that moment, they kept the items and were still paid, or the
  stock was still added. Both now check that it is the same live, online player with this shop's menu open, and do
  nothing otherwise.

## 1.0.9 — logged give and take for other mods

- **`EconomyManager.give(UUID, String, long, String type, String note)`** and
  **`take(UUID, String, long, String type, String note)`**: the balance change and its `transactions` row in one
  database transaction, so payments from other mods (dungeon and raid rewards, dailies, refunds, wagers) show up in
  `/eco history`. A give's row has no sender (the server), a take's no receiver. `type` is upper-cased and cut to
  16 characters (blank: `EXTERNAL`), `note` to 255. Works for offline players too (it credits the wallet directly).
- The old `give(UUID, String, long)` and `take(UUID, String, long)` are unchanged, still without a row, so existing
  callers keep working.

## 1.0.8 — mail extras: other mods' attachments

- **Mail can carry more than items and coins.** Another mod attaches a `MailExtra(type, data)`
  (`MailDraft.Builder.extra(...)`) and registers a `MailExtraHandler` for its type with
  `EconomyMail.registerExtra(type, handler)`; the handler says whether the player can take it now (`canClaim`), gives
  it (`claim`: given / already had / failed) and describes it (`describe`). Eden_LD 1.3.135 uses it to mail hub themes,
  profile backgrounds and titles.
- **Claiming stays all or nothing.** Every extra is checked before anything is given: when one can't be claimed now
  (its type has no handler — that mod is missing — or the handler refuses), the mail stays unclaimed and the claim
  answers `ClaimStatus.BLOCKED` with the reason; Claim all skips such mails (`ClaimResult.blocked`). Otherwise the
  items, coins and extras are given together. Something the player already owns counts as claimed; an extra that
  still can't be given after the claim was recorded (they logged out meanwhile, the handler fails) arrives as an
  *Undelivered attachments* mail (lasting `mail.maxExpiryDays`, or the original mail's time when longer) instead of
  being lost. A mail still holding claimable extras can't be deleted.
- **Extras that can never be claimed** (their mod is gone, or the handler says they name something that no longer
  exists, `MailExtraHandler.permanentlyRefused`) don't trap a mail: claiming hands out its items, coins and other
  extras and keeps the dead ones in a new *Undelivered attachments* mail (nothing is dropped), and a mail holding only
  such extras can be deleted by the player (Claim all leaves it alone).
- **Database:** the `mail` table gets an `extras` column (JSON, empty for none), added on start to an existing
  database — mail already stored is kept and has no extras.
- **Don't roll back below 1.0.8 once extras mail was sent.** 1.0.7 doesn't read the `extras` column: a mail with only
  extras looks empty there (players can delete it unclaimed), and one claimed under 1.0.7 for its items loses its
  extras for good. If a rollback can't be avoided, recall those mails first (`SELECT id FROM mail WHERE extras <> ''`).
- Old API shapes still work: `Mail`, `SentMail`, `MailDraft` and `ClaimResult` keep their earlier constructors
  (no extras), so Duels_LD and other senders need no change.

## 1.0.7 — TAKE: stock back out of a shop listing

- **New TAKE button** («ЗАБРАТИ») on a player shop's listings, next to RESTOCK, for the owner. It moves stock —
  typically what the shop bought from players — back into the owner's inventory, while the listing, its prices and
  its limits stay. Before, the only way out was REMOVE and creating the listing again (player request #3).
- The dialog mirrors RESTOCK: a quantity with +16 / +32 / +64 / +128 and ALL, where ALL is as much as both the
  stock holds and the inventory has room for. The stock is decremented in one statement before the items are
  handed over, so a sale racing the take can't hand the same items out twice.
- Admin shops have infinite stock and no TAKE button.

## 1.0.6 — EMI makes room for the purse

- **EMI's item list keeps out of the open purse.** With EMI installed, opening the purse reflows EMI's list into the
  full-height strip beside the panel; closing it gives the space back. Optional: loaded only when EMI is present
  (`emi` entrypoint, compile-only against EMI 1.1.24's API).

## 1.0.5 — the inventory purse

- **A purse in the survival inventory**, like Numismatic Overhaul's: a money bag button at the inventory's top right
  opens a panel beside it with your balance and a row per coin (bronze, silver, gold, emerald). ▲ / ▼ pick how many
  of each coin (Shift: 10; the mouse wheel works too); clicking a coin takes as many as you can afford, up to a
  stack, and right-clicking clears it. **Withdraw** pays out exactly the coins you picked.
- The panel follows the inventory when the recipe book opens and is drawn over everything; in a window too narrow
  for it beside the inventory it overlaps the inventory's right edge. Its balance refreshes after every coin deposit
  or withdrawal, from the purse or anywhere else.
- For other mods: `Coins.withdraw(player, Map<CoinItem, Long>, …)` and `CoinNetworking.withdrawCoins` pay out exact
  coins; `CoinNetworking.sendBalance(player)` refreshes a player's purse.

## 1.0.4 — daily sell limits; the shop title names its owner

- **Fix: every shop was titled "LeDok's Wares".** The title now names the owner ("Mushroom's Wares" /
  «Товари Mushroom»); admin shops read "Server Wares" / «Товари сервера».
- **Daily sell limits per player.** A sell listing can limit how many items each player may sell to it per
  shop day; the listing shows "Today: 12 / 64". The shop day starts at 05:00 Kyiv by default
  (`shop.dailyResetTime`, `shop.dailyResetZone`). Counts live in the database (`shop_daily_sales`, pruned after a
  week), so restarts change nothing.
- **Admin shops buy up to the daily limit, renewed every day**, instead of a one-off buy cap that was spent down
  and never refilled. A listing without a daily limit buys nothing ("NOT BUYING"). The admin-shop form drops its
  buy cap field.
- **Optional anti-farm cap** on coins one player earns per day from all admin shops: `shop.adminSellDailyCoins`
  (0 = off), raised per group with the LuckPerms meta `economy_ld.shop_daily_sell_coins` (Prime).
- **Migration:** on first start, what was left of each admin sell listing's buy cap becomes its daily limit.
- Player shops keep their buy cap and the owner's wallet; the daily limit is an optional extra per listing.
- Clear toasts when a sale is refused for a limit: how many more you may sell today, or how many coins.

## 1.0.3 — tag-driven browse categories; Spells, Accessories and Relics

- **Three new categories** in the shop and auction house sidebars: **Spells** (spell scrolls and spell books),
  **Accessories** (rings and necklaces) and **Relics** (trinket relics).
- **Categories are item tags now**: `economy_ld:auction_category/<name>`, one per category, so a datapack can
  extend them without a rebuild. Default tags ship with the entries above, plus Potions_LD's healing potions
  (`potions_ld:healing_potion_1`–`6`, which aren't potion items) under **Potions**. The old item-class checks
  still apply when no tag holds an item.
- **Each item sits in one category**, the first in sidebar order that takes it (Spells, Accessories and Relics
  come before Weapons and Armor, so a relic sword is a relic). Enchanted stays a filter across the others.
- The panels' minimum height grew (shop 330, auction house 360) so the twelve category buttons fit; smaller
  windows draw the whole screen a little smaller, as before.

## 1.0.2 — full-size screens at any GUI scale; wallet bar in Eden_LD

- **Nothing is hidden at GUI scale 3 or 4.** The shop and the auction house used to switch to a compact layout
  in narrow windows, which dropped the category sidebar, your balance, the listing count, the item ids and
  (in the auction house) the SELLER and BUYOUT columns. On a 1920×1080 screen that happened at every GUI scale
  above 2. Now, when the window is narrower than the full layout (740 wide for the shop, 660 for the auction
  house), the whole screen is drawn smaller instead, and every part stays on screen.
- **The wallet bar moved to Eden_LD's Mail tab.** The inbox's WITHDRAW / DEPOSIT ALL bar went away when mail
  replaced the inbox; it's back under the mail in Eden_LD 1.1.4. For other mods: `CoinNetworking.withdraw` and
  `CoinNetworking.depositAll` run a wallet action on the server with the usual toasts, and the new
  `EconomyEvents.COINS_MOVED` fires after a coin deposit or withdrawal commits. The unused
  `WalletActionC2SPacket` is removed.

## 1.0.1 — the 1.0 release

Everything since the owo-lib builds, rebuilt on VectorLib. (1.0 was an untagged test build; 1.0.1 adds the
tutorial part ids.)

### Screens

- **Shop, auction house and money bag screens on VectorLib** (0.2.6, bundled), replacing owo-lib. Parchment and
  vanilla themes behind the gear button; the choice is saved in `config/economy_ld-client.json` and survives
  restarts.
- **Panels sized like vanilla screens**: centered and capped at a design size, so GUI scale 1 on a big monitor
  shows a panel, not a stretched sheet. Long lists scroll smoothly (only the visible rows are built).
- **Toasts** for every result: one HUD overlay in the bottom-right corner, 160 wide and taller when the text is
  long, the same with or without a screen open, merged as ×N, with a ✕ to close them early.
- **The coin icon** replaces the "LC" text wherever money is shown on screen, in toasts and in tooltips.
- **Tutorial part ids**: the shop names its parts for VectorLib's Spotlight and NPCs_LD's `highlight` /
  `part_shown`: `economy_ld:shop/balance`, `economy_ld:shop/buy/<item id>` and `economy_ld:shop/sell/<item id>`.

### Coins

- **Bronze, silver, gold and emerald coins** worth 1, 100, 10,000 and 1,000,000 LC, stacking to 99, with
  pictures that grow with the stack (up to 16, 32, 64, 99). They are a bearer form of the wallet: right-click to
  deposit a stack, sneak + right-click or `/deposit` to deposit everything carried, `/withdraw <amount>` to pay
  out in the fewest coins. No recipes and no mob or chest loot; coins come from quests and rewards. Deposits are
  refused in creative mode.
- **Money bag**: click one coin type onto another to bag them; it holds any mix in one slot, shows its total and
  contents in the tooltip, and its tie shows the most valuable coin inside. Right-click it in hand for a screen
  that takes out 1, 10 or a stack of any coin (making change), takes everything, or deposits the bag.
- **Economy LD creative tab** with the three blocks and the four coins.

### Mail

- **Mail replaces the delivery inbox.** Auction results, offline payments, returned coins and other mods'
  rewards arrive as mail, read and claimed in Eden_LD's Mail tab. One tick's deliveries for one topic share a
  mail. Claiming is recorded before anything is handed over, so it can't pay twice. Automatic mail expires
  after `mail.systemExpiryDays` (7), staff mail after up to `mail.maxExpiryDays` (30).
- **Mail API** for other mods (`EconomyMail`, `MailDraft`, `EconomyEvents.MAIL_CHANGED`) and the
  `EconomyEvents.PURCHASE` event.

### Shops and the auction house

- **Auction Block**: opens the auction house; `auction.accessMode` picks the block, `/ah`, or both.
- **Shop protection**: only the owner, or staff with `economy_ld.admin.shop.break`, can break a shop; only
  staff can break an admin shop. Explosions and withers can't destroy shops. A removed shop's stock goes to the
  owner's inventory, or to their mail when they're offline or it doesn't fit — it is never lost.
- **Buyout** turns off once a bid reaches the buyout price, and once the auction has ended.
- `/ah sell` is removed (the auction house opens from its block or `/ah`).

### Commands and integration

- **`/eco give` and `/eco set`** take a player selector or the name of an offline player who has joined
  before, and every change is written to `/eco history`. **`/baltop`** lists the richest wallets.
- A readable message for unknown players in `/ah bonus_listing_limit`.
- **BusyLib is optional**; when installed, listing an auction is blocked during a duel, dungeon, raid or mob
  arena.
- **FTB Quests** coin reward (`economy_ld:currency`); a failed payout is mailed instead of lost.
- `currency.name` defaults to `LC`.

### Storage

- **SQLite only**; MariaDB support is removed. The database opens when a world's server starts and closes when
  it stops, so loading a second world in one single-player session no longer crashes, and a client that only
  joins servers creates no database.
- Wallets are created at login, so by-name commands find everyone who has joined.
- Indexes on the busiest lookups; removing a shop or a listing reads and deletes it in one transaction.
- Wallets are capped at 10^15 LC, so balances can't overflow.

### Fixes

- Removing a listing could hand its stock out twice (double click, or a sale at the same moment).
- Items owed to a player who logged out or died during a database step (a purchase, a refund, a mail claim)
  were lost; they now arrive as *Undelivered items* mail.
- Deliveries needing more than 36 stacks became mail nobody could claim; they're now split into several mails,
  and staff mail is capped at 36 items.
- Mail queued while the server was stopping could be lost.
- A failed offline `/pay` never refunded the sender.
- An auction could be listed to run for any length; the server now accepts 60 seconds to 7 days.
- Selling or listing items could take worn armor or the off-hand item; only the 36 main slots are used.
- Claiming coins from the old inbox deleted the delivery before crediting the wallet, so a failed write lost
  the coins; a mail claim pays its coins in the same transaction that marks it claimed.
