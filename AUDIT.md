# Economy_LD audit (2026-12-19)

**Target:** Economy_LD **1.0.9**, the version on the live server: commit e45de0c (1.0.8) plus the uncommitted logged
give/take. Line numbers refer to that source. 1.0.9 changed only `AbstractJdbcEconomyDatabase`, `EconomyDatabase`
and `EconomyManager`, so every finding applies to 1.0.8, the pack's client jar, as well.

**Platform:** Minecraft 1.21.1, Fabric (loader 0.19.x, Fabric API), Mojang mappings, Java 21.
- **Bundled:** VectorLib 0.2.6 and sqlite-jdbc 3.49.
- **Optional:** BusyLib, LuckPerms, FTB Quests, EMI.
- **Required on:** both server and client.

**Architecture:**
- **Database:** one SQLite file; every database call runs as a `CompletableFuture` on one single-thread executor
  (`economy-ld-db`). Results return to the server thread with `server.execute`.
- **Client:** VectorLib canvas screens for the shop, auction house and money bag, plus a vanilla-widget purse in
  the survival inventory.

**Mechanics:**
- wallets
- player and admin shop blocks, with daily sell limits and TAKE
- auction house with escrowed bids, buyout, anti-snipe and 7-day max duration
- mail with expiry and claim
- physical coins and money bag
- admin, pay and coin commands
- FTB Quests reward
- public API: give/take, logged give/take, mail, events

**Totals:** Critical 1, High 1, Medium 6, Low 16.

**Status:** C1 and H1 fixed in 1.0.10, M1–M6 in 1.0.11, the Lows in 1.0.12. LeDok's decisions (2026-12-24), done in
1.0.14: M1 items deleted but kept for a restore (`/eco expired`), M2 WAL on, M5 caps confirmed, L11 fee on
max(start, buyout). Still open: L8 for player credits (not worth it).

---

## Critical

### C1. Selling into a listing whose shop row no longer exists pays the seller from nothing — FIXED in 1.0.10
- **Where:**
  - `db/AbstractJdbcEconomyDatabase.java:868-950`: `sellItem` reads `shop_listings` without its shop. The owner
    debit is guarded by `if (!adminShop && ownerUuid != null)` (`:931`), but the seller credit (`:950`) always runs.
  - `:571` (`addListing`), `:683` (`takeStock`), `:754` (`restockListing`): none of these check that the shop row
    exists.
  - `db/SqliteEconomyDatabase.java:19-21`: no connection runs `PRAGMA foreign_keys=ON`, so the
    `FOREIGN KEY … ON DELETE CASCADE` on `shop_listings` (`:73`) does nothing.
  - `screen/ShopBrowseScreenHandler.java:46-52`: `stillValid` checks only distance, so the menu keeps working after
    the shop is deleted.
  - `block/ShopBlock.java:216-260`: `ensureShopRecord` upserts only when a field changed, so a block entity that
    comes back with an old `shop_id` never gets its row back.
- **Problem:** A listing can exist without its shop row. Selling to it credits the seller and debits nobody. This
  happens when an open menu outlives the shop (`ShopBlock.onRemove` → `deleteShop`), or when a shop block entity is
  restored by a block-copying or block-moving tool. `buyItem` uses an inner JOIN, so buyers simply fail, which hides
  the problem.
- **Impact:** Unbounded currency creation: up to `MAX_PRICE` (1e12) × 64 operations per sale, until the 1e15 wallet
  cap. The items sold can be taken back out with TAKE. It needs a modified client or a block-copy tool. The
  transaction log shows `SHOP_SELL` with a null sender.
- **Fix:**
  - In `sellItem`, `takeStock`, `restockListing` and `addListing`, JOIN `shops`, and abort when the row is missing
    (or when `!adminShop && ownerUuid == null`).
  - Enable `PRAGMA foreign_keys=ON` in `connection()`.
  - Make `stillValid` require the block entity at `blockPos` to still carry this `shopId`.
  - Have `ensureShopRecord` upsert whenever the row is missing.

## High

### H1. Shop sell and restock take items from a player who may already have logged out — FIXED in 1.0.10
- **Where:** `network/ShopNetworking.java:137` (sell) and `:332` (restock).
- **Problem:** Both run `InventoryOps.removeMatchingItems(context.player(), …)` inside the `server.execute` callback
  after the asynchronous `getListings`. They use the `ServerPlayer` captured when the packet arrived, and nothing in
  the mod checks `hasDisconnected()`, re-resolves the player by UUID, or checks `containerMenu == menu`.
  - If the player disconnects (or respawns with keepInventory) in between, `PlayerList.remove` has already saved
    their inventory. The items are taken from a discarded object while the database credits money (sell) or adds
    stock (restock).
  - The auction house (`AuctionNetworking`) and coin deposits remove items synchronously before going async, so they
    are not affected.
- **Impact:** Items or coins are duplicated: a sale is paid for items the saved inventory still holds, and restock
  then TAKE duplicates any item. The window is one database round trip, and it widens when the database queue is
  busy (see M2).
- **Fix:**
  - At the start of each callback, resolve `server.getPlayerList().getPlayer(uuid)`.
  - Abort if the result is null, isn't `context.player()`, `hasDisconnected()`, `!isAlive()`, or
    `containerMenu != menu`.
  - Better: remove the items synchronously in the packet handler and refund on failure, as the auction house
    already does.

## Medium

### M1. Expiring system mail permanently deletes escrowed coins and items — coins FIXED in 1.0.11; items kept for a restore in 1.0.14
- **Where:** `db/MailSql.java:113` (default expiry `systemExpiryDays`, 7) and `:362-375` (`cleanExpired`
  hard-deletes mail, items and status).
- **Problem:** These all arrive as expiring system mail:
  - auction payouts, won items, and expired or canceled returns (`AbstractJdbcEconomyDatabase` settlement paths)
  - offline `/pay` (`command/PayCommand.java`, where the sender is already debited)
  - returned shop stock, returned coins and undelivered items

  Nothing is credited or logged when such mail expires.
- **Impact:** A player away for more than 7 days permanently loses money other players paid them, items they won,
  and their own returned items.
- **Fix:** Never expire mail that carries settled coins or items: give it a no-expiry flag or a long expiry, or
  credit the coins to the wallet when it expires. At minimum, log what is destroyed.

### M2. Server-wide stall: unthrottled packets do heavy work on the single database thread — FIXED in 1.0.11 (rate limit, write-free balance reads; WAL in 1.0.14)
- **Where:**
  - `network/AuctionNetworking.java:213, 277, 363, 431-432`: every bid, buyout and cancel loads and decodes all
    active auctions (`getActiveAuctions`), and failures load them again in `explainAuctionFailure`.
  - `network/CoinNetworking.java:258-297`: purse BALANCE and WITHDRAW.
  - `db/AbstractJdbcEconomyDatabase.java:143`: `getBalance` runs `upsertWallet`, two write statements, on every
    read.
  - `db/SqliteEconomyDatabase.java:19-21`: a new connection per call, and no WAL.
- **Problem:** There is no per-player cooldown on any C2S packet, and the executor queue is unbounded.
- **Impact:** One modified client can back up `economy-ld-db`. That delays every shop, auction, mail and coin
  operation for all players, and widens H1's window.
- **Fix:**
  - Add a per-player cooldown (for example 250 ms) and drop actions while one is in flight.
  - Use single-row lookups (`WHERE id = ?`) and return a failure reason from the database.
  - Make `getBalance` read-only (update the name only on join).
  - Use one long-lived connection with `journal_mode=WAL` and `synchronous=NORMAL`.

### M3. Every auction action resyncs the whole market to every online player — FIXED in 1.0.11 (viewers only)
- **Where:** `network/AuctionNetworking.java:92-108`, called after every successful place, bid, buyout and cancel
  and from `/ah`.
- **Problem:**
  - It sends all active listings with full item NBT to every player, not just players with the screen open.
  - It costs one `getBalance` (a write, see M2) per player.
  - The player list is copied on the database thread (`:94-95`), which can race joins and leaves. The future has no
    error handler, so a failed sync is silent.
- **Impact:** Database and network load grows as listings × players × actions; a one-coin bid triggers a full
  resync.
- **Fix:**
  - Sync only players with the screen open, and send deltas.
  - Read the balance without the upsert.
  - Copy the player list inside `server.execute`.

### M4. Auction `accessMode` is only enforced when the screen opens — FIXED in 1.0.11
- **Where:** `network/AuctionNetworking.java:55-65` (handlers), against `command/AuctionCommand.java:80-89` and
  `block/AuctionBlock.java:75`.
- **Problem:** Place, bid, buyout and cancel never check `accessMode`, `economy_ld.auction.remote` or distance to
  an Auction Block.
- **Impact:** In `block` mode, a modified client trades from anywhere without the remote-access permission.
- **Fix:** Gate each handler on the mode plus the remote permission or a recent Auction Block interaction (position
  and time stored per player).

### M5. A shop's listing count and item NBT are unbounded, so its sync can disconnect visitors — FIXED in 1.0.11 (caps 48 / 16 KB, confirmed by LeDok)
- **Where:** `network/ShopNetworking.java:172-199` (AddListing parses the client's NBT, with no per-shop cap and no
  rate limit), `network/packet/s2c/ShopListingsSyncS2CPacket.java:51-66` (one packet with every listing's full
  NBT).
- **Problem:** Enough listings with large components exceed the S2C payload limit. Encoding then fails and the
  viewer is disconnected.
- **Impact:** A shop owner can make a shop that kicks everyone who opens it; it can also happen by accident. The
  database also grows without bound.
- **Fix:** Cap listings per shop (config or LuckPerms meta), cap the template's encoded size, and page the sync.

### M6. A shop item carrying block-entity data takes over the shop whose ID it holds — FIXED in 1.0.11
- **Where:** `block/ShopBlock.java:150-152, 243-246`; `ShopBlockEntity` doesn't override `onlyOpCanSetNbt()`.
- **Problem:** `setPlacedBy` keeps any `shop_id` already loaded from the item and upserts it with the placer as
  owner (`ON CONFLICT(id) DO UPDATE SET owner_uuid…`). That reassigns the original shop's listings, stock and sale
  income.
  - With an admin shop's ID, `is_admin` becomes 0 while the listings keep `stock = NULL`, which `buyItem` treats as
    unlimited stock credited to the new owner.
  - Two blocks then share one ID, and breaking either one deletes the shop.
- **Impact:** A shop and its income are taken over, or an admin shop turns into an unlimited player shop. Getting
  such an item needs creative pick-block with data (staff) or a mod that keeps block-entity data.
- **Fix:** On placement, always create a new ID, or drop a `shop_id` that already exists elsewhere. Override
  `onlyOpCanSetNbt()` to return true.

## Low

### L1. Admin-shop management rights are fixed when the menu opens — FIXED in 1.0.12
- **Where:** `block/AdminShopBlock.java:48-49` and `network/ShopNetworking.java:509-519`.
- **Problem:** `canManage` trusts `menu.isOwnerOrOperator()`.
- **Impact:** Staff keep manage rights after turning admin mode off or losing the node, until they close the
  screen.
- **Fix:** Re-check the admin mode and the permission in `canManage`.

### L2. RESTOCK is accepted on admin shops, and those items are lost — FIXED in 1.0.12
- **Where:** `network/ShopNetworking.java:317-320`; `db/AbstractJdbcEconomyDatabase.java:754`
  (`COALESCE(stock, 0)`).
- **Problem:** The UI hides RESTOCK on admin shops, but the server doesn't refuse it. The items are taken, the stock
  becomes finite, and `returnStockToOwner` returns nothing (the owner is null).
- **Fix:** Refuse restock when `menu.isAdminShop()`, as TAKE already does.

### L3. Follow-up work queued during shutdown never runs — FIXED in 1.0.12 (not yet tried on a real shutdown)
- **Where:** `manager/EconomyManager.java:455` (`shutdown` drains the executor in SERVER_STOPPED),
  `EconomyLdMod.java:95-110`, `item/Coins.java:152-164, 240-259`, `mail/EconomyMail.java:294-322`.
- **Problem:** Futures that finish while the executor drains post their second half with `server.execute`, and
  the server loop has already stopped. A buy that was paid, or a mail that was marked claimed, can lose its item
  hand-out; a withdraw can be debited with no coins.
- **Also:** On a 10 s timeout, `ServerRegistryAccess` is cleared while tasks still serialize items.
- **Fix:** Refuse new economy actions from SERVER_STOPPING on, and run the remaining follow-ups after the drain, or
  mail their results inside the transaction.

### L4. Mail delivery failures are silent — FIXED in 1.0.12 (no retry queue)
- **Where:** `manager/EconomyManager.java:414-423` (`deliverCurrency` / `deliverItem` always return a completed
  future), `mail/MailBatcher.java:87-93`, `item/Coins.java:171-175`.
- **Problem:** The `.exceptionally` handlers in `Coins.returnCoins` and the FTB Quests fallback are dead code. A
  failed insert is logged as "Lost a mail" and nothing is retried.
- **Fix:** Return the real send future, or persist pending deliveries and retry.

### L5. Unreadable items are dropped while the coins still move; one corrupt row blocks a whole queue — FIXED in 1.0.12 (shop listings not covered)
- **Where:** `db/MailSql.java:180-184` and `:430-433`; `db/AbstractJdbcEconomyDatabase.java:1381`
  (`processExpiredAuctions`).
- **Problem:** `parseOptional` returns EMPTY for items from a removed mod. The attachment is skipped but the
  auction settles, or the mail is marked claimed.
  - A row that fails to decode throws: it breaks that player's whole mailbox, or rolls back each expiry batch
    forever.
- **Fix:**
  - Treat an EMPTY result as a claim or settlement blocker and log it.
  - Catch decode errors per row and quarantine that row.

### L6. Name lookups can pick the wrong wallet — FIXED in 1.0.12
- **Where:** `db/AbstractJdbcEconomyDatabase.java:166, 184` (`LOWER(username) = LOWER(?)`, no `ORDER BY`, no
  unique constraint).
- **Problem:** After a player renames and someone else takes the old name, two wallets share it.
- **Impact:** Offline `/pay`, `/eco give|take|set|balance` by name can hit the stale wallet. `LOWER()` also forces
  full table scans.
- **Fix:** In `upsertWallet`, clear the name from other rows; add a `COLLATE NOCASE` index; or resolve names
  through the server's profile cache first.

### L7. LuckPerms permission checks ignore the player's contexts — FIXED in 1.0.12
- **Where:** `util/PermissionHelper.java:393-394` (`getPermissionData(QueryOptions.defaultContextualOptions())`).
- **Problem:** The query uses an empty context set, so nodes scoped by `server=`, `world=` and so on never match:
  scoped grants are ignored, and scoped denials fall back to the operator level.
- **Note:** `metaInt` (`:404`) does use the player's contexts.
- **Fix:** Use `getPermissionData()` with no arguments, or `contextManager.getQueryOptions(user)`.

### L8. The wallet cap destroys money silently — PARTLY FIXED in 1.0.12 (admin give/set and the give log; player credits still clamp — not worth it)
- **Where:** every credit uses `MIN(balance + ?, 1e15)`, e.g. `db/AbstractJdbcEconomyDatabase.java:468, 838, 950,
  1144, 1255, 1266, 1517`.
- **Problem:** The matching debit or claim takes the full amount, so anything above the cap disappears.
- **Also:** The 1.0.9 logged give writes the requested amount, not the amount actually credited (`:291`).
- **Fix:** Roll back when `balance + amount > MAX_BALANCE` instead of clamping.

### L9. A broken config silently falls back to defaults, including the database file — FIXED in 1.0.12
- **Where:** `config/ConfigLoader.java:151-156`.
- **Problem:** A JSON error logs one line and uses defaults. That resets fees, taxes and `adminSellDailyCoins`
  (which turns the anti-farm cap off), and at startup a custom `sqlite.file` silently becomes `economy_ld.db`.
- **Fix:** On a parse failure at startup, refuse to open the database; on reload, keep the current config and
  report the error.

### L10. `/ah cancel <prefix>` acts on the first matching auction — FIXED in 1.0.12
- **Where:** `command/AuctionCommand.java:188-201`.
- **Problem:**
  - It takes the first `startsWith` match among all auctions, even for a one-character prefix.
  - The permission check runs on the database thread.
- **Impact:** An admin can cancel an unintended auction; a player gets "own only" when someone else's auction
  matches first.
- **Fix:** Match only the caller's own auctions (unless admin), refuse ambiguous prefixes, and check the permission
  before going async.

### L11. Auction economy and notification gaps — FIXED in 1.0.12, the fee base in 1.0.14
- **Fee on start price only:** the listing fee ignores the buyout price (`network/AuctionNetworking.java:153`), so
  start 1 plus a market-value buyout costs no fee.
- **Bids above the buyout:** they are accepted (`:211`), which disables BUY NOW and still waits for the timer.
- **Stale notices:** "outbid" and "refunded" toasts use a snapshot taken before the transaction (`:213-221`,
  `:277-292`), so the wrong player or amount can be shown. The money itself moves correctly.
- **No sync on expiry:** clients are never resynced when auctions expire (`auction/AuctionExpiryTicker.java:29-32`,
  `affectedUuids` unused).
- **Fix:**
  - Charge the fee on `max(start, buyout)`.
  - Clamp bids at the buyout, or settle there.
  - Return the actual refunded bidder from the database.
  - Sync the affected players on expiry.

### L12. Bulk shop buys spill on the ground — FIXED in 1.0.12 (overflow is mailed)
- **Where:** `network/ShopNetworking.java:90` via `InventoryOps.giveOrDrop`.
- **Problem:** There is no free-space check. Up to 64 operations × per-op 3456 can drop hundreds of stacks, causing
  lag and items that despawn or get taken.
- **Fix:** Mail the overflow, or limit the number of operations to the free space.

### L13. Mail queries scan every player's unexpired mail — FIXED in 1.0.12
- **Where:** `db/MailSql.java:53-59` (`VISIBLE`); EXPLAIN shows it driven by the `mail_expires` index.
- **Problem:** The per-player filter is in the LEFT JOIN, so every list, claim or count walks all unexpired mail on
  the server.
- **Fix:** A UNION of the player's `mail_status` rows plus `audience = 'all'` mail, indexed.

### L14. All single-player worlds share one database — FIXED in 1.0.12 (dedicated servers unchanged)
- **Where:** `db/DatabaseFactory.java:13` (resolves against the game directory, not the world).
- **Problem:** Balances, shops and mail carry across worlds. Items serialized under one world's datapacks can decode
  as EMPTY in another (L5).
- **Fix:** On an integrated server, resolve the path against the world folder.

### L15. Shop and purse UX issues — FIXED in 1.0.12
- **Previous shop shows first:** the client menu always has shop ID 0 (`screen/ModMenus.java:20`), so a new shop
  screen first shows the last shop's listings until its own sync arrives. A late sync can overwrite it
  (`client/screen/ShopScreen.java:123-126`). It is display only; the server checks the real shop.
- **Restock "All" is wrong:** it counts 41 slots, armor and off-hand included (`client/screen/ShopScreen.java:502-504`),
  while the server takes from 36, so "All" fails when a match sits in the off-hand.
- **Hard-coded E key:** it closes the money bag and auction screens whatever the inventory key is bound to
  (`client/screen/MoneyBagScreen.java:153`, `client/screen/AuctionScreen.java:893`).
- **Per-frame allocations:** item stacks and formatted strings are rebuilt every frame in the purse panel
  (`client/InventoryPurse.java:271-306`).
- **Purse open state:** it isn't reset on disconnect.
- **Fix:**
  - Use an `ExtendedScreenHandlerType` that carries the shop ID, and ignore syncs for other shops.
  - Count `getInventory().items` only.
  - Use `options.keyInventory.matches(...)`.
  - Cache the purse values until they change.

### L16. Maintainability — FIXED in 1.0.12
- **Client classes in common code:** `network/ShopNetworking.java:3, 7, 365-369` and
  `network/AuctionNetworking.java:3, 8, 70-78` import client-only classes (`ClientPlayNetworking`, the client
  state). It is safe today only because those lambdas are never linked on a dedicated server.
- **Dead code:** `client/screen/CountdownCell.java` is unused.
- **No LinkageError guard:** `FtbQuestsIntegration.register()` (`EconomyLdMod.java:50-52`) isn't guarded, while
  `suggests: ftbquests "*"`.
- **Fix:** Move client receivers under `client/`, delete the dead class, and guard the integration or pin a version
  range.

---

## Potential concerns (not confirmed)
- **Creative-made coins:** coins or money bags made in creative (a forged `BAG_VALUE`, `/give`) can be handed to a
  survival player and deposited. `Coins.canDeposit` checks only the depositor's game mode. This matters only if
  non-staff ever get creative mode.
- **Click overrides on foreign slots:** the coin and bag click overrides use `slot.set` behind `allowModification`
  (`item/MoneyBagItem.java:58-100`, `item/CoinItem.java:195-207`). Another mod's ghost or filter slot that stores
  copies could mint value. Not checked against the pack.
- **Errors after commit:** if `setAutoCommit(true)` or `close()` throws after a successful `commit()`, the caller's
  refund runs on a committed sale or listing. Unlikely with sqlite-jdbc.
- **Proxy server switches:** on a proxy server switch (Velocity), client state may not be cleared if Fabric's
  `DISCONNECT` doesn't fire.
- **Auction sync size:** `AuctionListSyncS2CPacket` is unbounded, like M5's shop sync, and could exceed the payload
  limit with many heavy listings.
- **Purse button placement:** other inventory mods may use the same top-right corner as the purse toggle.
- **Client clock:** the client's clock drives the auction countdowns and button states. The server still decides.
- **Table growth:** `transactions` and finished `auctions` rows are never pruned.

## Coverage and limitations
- **Read:** all 94 main source files, the resources (lang parity, models, tags, loot tables, access widener) and
  the build files. The database layer, shops, auction house, mail/coins/commands and client/lifecycle were each
  reviewed in full and traced across files.
- **Verified by reading the code path:** C1 and H1.
- **Checked by machine:** mail and history query plans with SQLite EXPLAIN on the real schema; lang key and
  placeholder parity by script.
- **Not done:**
  - no runtime or multiplayer test of any finding, and no review of how the pack's other mods interact (Create
    contraptions, block-copy tools, proxies);
  - VectorLib itself and third-party APIs were trusted;
  - the live jar's bytes were not compared with this source. 1.0.9 was built from this tree, sha256 `52a31dec…`.
- **Checked and sound:**
  - auction escrow and settlement (single serialized transactions that re-check status and expiry);
  - mail claims (atomic, can't pay twice);
  - coin deposit, withdraw and money bag value conservation;
  - item matching (strict components);
  - price and operation overflow;
  - daily sell limits;
  - block protection against players and explosions;
  - payload registration;
  - client-state cleanup on disconnect;
  - the 1.0.9 logged give/take (balance and row in one transaction).
