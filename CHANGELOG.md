# Changelog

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
