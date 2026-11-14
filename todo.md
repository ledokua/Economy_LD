# Economy_LD — todo

Open work, roughly in release order. The README documents the current behavior, so anything changed below
needs a README pass too.

## Before the 1.0 release

- [x] **Mod icon** — the gold coin, scaled to 128×128 (`assets/economy_ld/icon.png`). Replace it with a
      dedicated icon whenever you like.
- [x] **CHANGELOG.md** — 1.0.1 (the 1.0 release) and 1.0.2.
- [x] **Commit and push.** 1.0.1 and 1.0.2 are committed and pushed to `origin/main` (2026-10-11).
- [x] **`libs/`** — `VectorLib-fabric-0.2.6.jar` is committed to match `vectorlib_version=0.2.6`; keep the
      two in step when VectorLib is bumped.
- [ ] **Tag the release commit** — there are no tags yet.
- [ ] **In-game test pass.** Tested live on 2026-10-11 (Economy_LD 1.0.2 + Eden_LD 1.1.4, deployed to the
      server, the pack and Prism the same day):
  - [x] The server starts cleanly with both: the database opens, nothing from either mod in the log.
  - [x] Joining works on the new pack; Eden's mailbox (now carrying the balance) arrives without errors.
  - [x] Eden Mail tab wallet bar: **Withdraw** of 1,231 paid 43 coins (12 silver, 31 bronze) and
        **Deposit all** put the 1,231 back — `COIN_WITHDRAW` and `COIN_DEPOSIT` rows in the database;
        the owner saw it working.
  - [x] A plain coin deposit by another player (52 LC, `COIN_DEPOSIT`).
  - [x] Staff mail to everyone (Eden Moderation window) sent.

  Still to test:
  - Two worlds in one single-player session (the crash fix), and a client joining a server creates no
    `economy_ld.db` of its own.
  - `/eco give <offline name> 100`, `/eco set <offline name> 0`, `/eco give @a 10`; each writes a row in
    `/eco history`.
  - `/ah bonus_listing_limit Nobody get` answers "has never joined this server".
  - Claim mail with coins in Eden_LD, single and Claim All; `/eco history` shows `MAIL_CLAIM`.
  - Coins: deposit a stack, sneak-deposit a mixed inventory, `/withdraw 12345` (1 gold, 23 silver,
    45 bronze), `/withdraw` with a full inventory (refused, balance untouched), tooltips show the coin,
    and a stack's picture changes at 17, 33 and 65 coins.
  - Money bag: click silver onto bronze → bag; click coins onto the bag; right-click it in the inventory to
    take coins out until it collapses back into a single stack; the tie color changes at 100, 10,000 and
    1,000,000.
  - Eden Mail tab wallet bar, the edge cases: Withdraw with too little money and with a full inventory
    (refused, balance untouched); Deposit all with no coins; the balance updating after a right-click
    deposit or `/withdraw` while the tab is open.
  - Bag screen (right-click the bag in hand): take 1 / 10 / stack of each coin, including bronze from a
    silver-only bag (change); TAKE ALL; DEPOSIT; the screen closes when the bag is gone; works from the
    off-hand too.
  - Bug-fix pass (2026-10-10): double-click REMOVE on a stocked listing returns the stock once; a bid at or
    above the buyout price greys out BUYOUT; a 40-stack shop removal arrives as two mails, both claimable;
    log out during a purchase and the items arrive as *Undelivered items* mail; selling never takes worn
    armor or the off-hand.
  - Shops: a second player can't break your shop; staff can, and the stock lands in your inventory, or in
    a *Shop removed* mail when you're offline; TNT and a creeper next to a shop leave it standing.
  - 1.0.4 daily sell limits: an admin listing with a limit of 64 takes 64 per player and then refuses
    ("DAILY LIMIT REACHED"), "Today: n / 64" counts up, the count resets at 05:00 Kyiv; a listing without a
    limit says NOT BUYING; `shop.adminSellDailyCoins` and the LuckPerms meta cap the total; a player shop's
    limit works on top of its buy cap; migrated admin caps show up as daily limits; shop titles name the owner.
  - 1.0.5 purse: dev-tested 2026-11-14 (opens, picks, exact coins paid out, balance refreshes, recipe book).
    Still to see on the server: with Eden's and Codex's buttons above the inventory, and with Trinkets' slots.
  - Screens at GUI scale 3 and 4 on 1920×1080 (1.0.2: the whole shop / auction house scales down, sidebar,
    balance and every column still visible), at GUI scale 1 on a large monitor (centered panel, not
    stretched); the coin glyph wherever `LC` used to be; a long auction list scrolls
    smoothly.

## Design decisions still open

- [x] **Wallet bar** (2026-10-11) — lives in Eden_LD's Mail tab now (balance, Withdraw, Deposit all), via
      `CoinNetworking.withdraw` / `depositAll` and the `COINS_MOVED` event; the orphaned wallet packet is gone.

- [ ] **Mail expiry** — the inbox became mail (read in Eden_LD); expiry is now `mail.systemExpiryDays` (7)
      and `mail.maxExpiryDays` (30), but expired mail is still deleted with its items and coins, on
      real-world time.
- [x] **Currency name** — decided 2026-10-10: it stays `LC` for now. `currency.name` is still read by
      nothing; only `currency.symbol` is shown.
- [x] **Shop protection** (2026-10-10) — only the owner or `economy_ld.admin.shop.break` breaks a shop,
      explosions and withers can't, and removed stock goes to the owner's inventory or mail.
- [ ] **No player-facing history.** `/eco history` is operator-only, so a shop owner cannot audit their
      own sales.
- [ ] **Server branding in defaults** — the shop screen title is "LeDok's Wares".
- [ ] **Database housekeeping** — `transactions` and `auctions` still grow forever (pruning is a policy
      call). Done 2026-10-10: indexes, and shop removal deletes its listings. Old orphaned listings from
      earlier versions are left in place.
- [ ] **Single player shares one economy across all worlds** — the database file lives in the game
      directory, not the world save. Moving it into the world folder would give each world its own economy.

## Coins

Shipped: bronze / silver / gold / emerald coins (1 / 100 / 10,000 / 1,000,000 LC, stack 99), deposit by
right-click / sneak / `/deposit`, `/withdraw <amount>`, the money bag, the Economy LD creative tab, and the
`economy_ld:coin` font glyph used for money on screens, toasts and tooltips.

- Decided against for now: coin mob drops and chest loot (coins come from quests and rewards), a death
  drop of wallet money, and configurable coin values.
