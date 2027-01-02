# Economy_LD

A server economy for Minecraft **1.21.1** (**Fabric**): one wallet per player, player-run shop blocks,
admin shops with infinite stock, a global auction house with bidding, buyout and anti-snipe, and **mail**:
every auction result, offline payment and other mods' reward arrives as a mail, read in
[Eden_LD](../Eden_LD)'s Mail tab.
Balances live in a SQLite database, and money can leave the wallet as physical coins. Every screen is
drawn with [VectorLib](../VectorLib), which ships inside the jar.

> Status: 1.0.19. **The mod is required on the server and on every client** — a Fabric client
> without it is disconnected at login. **Mail is deleted when it expires** (7 days for automatic mail by
> default) with any unclaimed items; unclaimed coins in mail to named players go to their wallets first.
> See [Mail](#mail).

Version 1.0.10 · Java 21 · Fabric Loader 0.19.3+ · source and issues at
[github.com/ledokua/Economy_LD](https://github.com/ledokua/Economy_LD) · Discord **ledokua**.

## Contents

[Getting started](#getting-started) · [Money](#money) · [Coins](#coins) · [Player shops](#player-shops) ·
[Admin shops](#admin-shops) · [The auction house](#the-auction-house) ·
[Mail](#mail) · [The screens](#the-screens) · [Commands](#commands) ·
[Permissions](#permissions) · [Config](#config) · [Storage and backups](#storage-and-backups) ·
[File locations](#file-locations) · [Troubleshooting](#troubleshooting) · [Known limits](#known-limits) ·
[What it does not do](#what-it-does-not-do) · [Compatibility](#compatibility) ·
[For developers](#for-developers) · [License](#license)

## Getting started

1. Install **Fabric API** and Economy_LD on the server **and on every client**. VectorLib and the SQLite
   driver are bundled in the jar, so that is the whole install.
   [BusyLib](https://github.com/ledokua/BusyLib) is optional — with it, listing an auction is blocked
   mid-fight; without it nothing is. [Eden_LD](../Eden_LD) shows mail; without it mail is stored but
   nobody can open it.
2. Start the server once. `config/economy_ld.json` and `economy_ld.db` are created with defaults.
3. `/give @s economy_ld:shop_block`, or take one from the **Economy LD** creative tab — the blocks have
   no recipe, so every shop block on the map comes from staff or from a kit. Place it, right-click it, and
   press **+ NEW LISTING**.
4. `/give @s economy_ld:auction_block` — right-click opens the auction house; `/ah` does the same from
   anywhere. What the auction house owes you arrives as mail.
5. `/eco give <player> 1000` to seed a wallet, then `/balance` to check it.

## Money

One wallet per player, holding a whole number of coins — there are no fractions. Money can also leave the
wallet as physical [coins](#coins). A new player starts at 0, and the wallet row is created the first time
they log in, so every by-name command below finds anyone who has ever joined. The screens and toasts show
amounts with the gold coin drawn after the number; chat command replies print the configured symbol
instead: `1,250 LC`.

| What | How it works |
|---|---|
| Currency name | `LC` — `currency.name` in the config. **Nothing reads this key**; only the symbol is ever shown |
| Symbol | `LC` — `currency.symbol`, appended in command replies and the FTB Quests reward label. Screens, toasts and coin tooltips draw the gold coin instead |
| Range | 64-bit whole numbers, with no ceiling and no overflow guard on the wallet itself. Prices — shop, auction, bids — are capped at 1,000,000,000,000 |
| Starting balance | 0, not configurable |
| Offline players | Can be paid if they have joined once; `/pay` then mails them the coins. Other mods can credit a wallet directly, online or not |
| Renames | The wallet stores the last known name and refreshes it at every login, so a player who renamed while offline resolves under the old name until they next join |

`/eco give`, `/eco set`, `/eco take`, `/eco history`, `/ah bonus_listing_limit` and `/pay` match an online
player by name first and fall back to the wallet table, so offline players are reachable by name.
`/eco balance` goes straight to the wallet table. Either way the lookup is case-insensitive, and a name
that has never joined is answered with *"has never joined this server"* — *"has no wallet record."* from
`/eco balance`. Players who last joined before this version get their wallet row at their next login.

`/baltop` reads the same table, so everyone who has ever joined appears, including at 0.

Transfers, shop trades and auction settlements are written to a transaction log that `/eco history` reads
back:

| Type | Written when |
|---|---|
| `PAY` | A `/pay` transfer commits (note `offline` when it was mailed) |
| `SHOP_BUY` / `SHOP_SELL` | A shop trade commits; the note is `<n> items` |
| `AUCTION_FEE` | A listing fee is charged |
| `AUCTION_BUYOUT` / `AUCTION_SOLD` | An auction is bought out, or settles with a winning bid; the note is `tax <n>` |
| `ADMIN_GIVE` / `ADMIN_TAKE` / `ADMIN_SET` | `/eco give`, `/eco take` or `/eco set` succeeds; the note is the issuing admin |
| `COIN_DEPOSIT` | Coins or money bags are deposited; the note is `<n> stacks` |
| `COIN_WITHDRAW` | `/withdraw` pays out; the note is `<n> coins` |
| `MAIL_CLAIM` | Coins are claimed from a mail; the note is `mail:<id>` |

The log is not a complete audit trail: every coin credited straight to a wallet through the API is not
logged, which means FTB Quests rewards, NPCs_LD dialog actions and Duels_LD or Arenas_LD payouts that skip
mail never appear in `/eco history`.

## Coins

Coins are money you can hold: four items that carry value outside the wallet, so it can sit in a chest,
change hands in a trade, or drop on death like any other item. Shops and the auction house still pay from
the wallet only — deposit coins before you spend them.

| Coin | Worth |
|---|---|
| Bronze Coin | 1 LC |
| Silver Coin | 100 LC |
| Gold Coin | 10,000 LC |
| Emerald Coin | 1,000,000 LC |

Coins stack to 99, so a full stack is always worth less than one coin of the next tier. The values are
fixed in the mod, not in the config. The tooltip shows what one coin, and the whole stack, is worth, and
the stack's picture grows with it: one coin up to 16, two up to 32, three up to 64, a pile above that.

| Action | What happens |
|---|---|
| Right-click with coins | The held stack is deposited into your wallet |
| Right-click with a money bag | Opens the bag (see below) |
| Sneak + right-click with coins or a bag | Every coin and bag you carry is deposited — hotbar, inventory and off-hand |
| `/withdraw <amount>` | Takes the amount from your wallet and pays it out in the fewest coins: 12,345 LC is 1 gold, 23 silver and 45 bronze |
| The wallet bar in [Eden_LD](../Eden_LD)'s Mail tab | Shows your balance; **Withdraw** an amount as coins, or **Deposit all** you carry |
| The **purse** in the survival inventory | The money bag at the inventory's top right opens a panel beside it: your balance and one row per coin. ▲ / ▼ pick how many of each (Shift: 10, or the mouse wheel over a row); clicking a coin takes as many as you can afford (up to a stack), right-clicking clears it. **Withdraw** pays out exactly those coins. With EMI installed, EMI's item list makes room for the open panel |
| `/deposit` | Same as sneak + right-click, without holding anything |

A withdrawal is refused before anything is taken when the coins would not fit in your 36 main inventory
slots; partial stacks of the same coin are topped up first. Money always moves before the coins do: a
deposit removes the coins and then credits the wallet, and a withdrawal debits the wallet and then hands
the coins out. If a deposit's database write fails the coins come back — to your inventory, or to your
mail as *Returned coins* if you logged out in the meantime — and a withdrawal that
completes after you logged out or died is refunded to the wallet. Deposits are refused in creative mode,
where coins can be taken from the creative tab for free.

A **Money Bag** holds any mix of coins in one slot. In an inventory, click one coin type onto a different
one and they become a bag; click more coins, or another bag, onto it to add them; right-click it with an
empty cursor to take out the largest coins it holds, up to a stack at a time. Right-clicking a bag in your
hand opens it: one row per coin with buttons to take 1, 10 or a stack, plus **TAKE ALL** and **DEPOSIT**.
Any coin can be taken while the bag's value covers it, so a bag of gold pays out silver or bronze too —
it makes change. When what is left fits in one stack of a single coin, the bag turns back into that
stack. Its tooltip lists the total and the coins
inside, and its tie shows the most valuable coin in it: bronze, silver, gold or emerald.

Coins have no crafting recipe and no mob or chest loot. They enter the world through `/withdraw`, `/give`,
the creative tab, or whatever quests, kits and rewards a server hands out — FTB Quests' ordinary item
reward works as is.

## Player shops

A **Shop Block** is a storefront owned by whoever places it. Anyone can right-click it to browse; only the
owner sees the management buttons. Operators get **no** override on a player shop. A shop trades whether or
not its owner is online — buys credit their wallet and sells debit it around the clock.

A listing is one item with an optional buy price, an optional sell price, an *items per operation* count
an optional buy cap and an optional **daily limit** per player. Stock is real: the owner must move items into the listing with **RESTOCK**, buying
drains it, selling into the shop refills it, and the money moves between the buyer's and the owner's
wallets with nothing taken in between.

| Action | Who | What happens |
|---|---|---|
| Place the block | Anyone holding it | The placer becomes the owner. A block placed with no player owner (`/setblock`, a structure) is claimed by the first player who right-clicks it |
| **+ NEW LISTING** | Owner | Pick an item out of your inventory, set prices, per-op, buy cap and daily limit. The listing starts at **0 stock** |
| **EDIT** | Owner | Rewrites both prices, per-op, the buy cap and the daily limit. Stock is untouched |
| **RESTOCK** | Owner | Moves items from your inventory into the listing's stock. `+16 / +32 / +64 / +128` chips and `ALL` |
| **TAKE** | Owner | Moves stock back into your inventory — what the shop bought from players, or what's left — while the listing, its prices and limits stay. Up to what the stock holds and your inventory has room for |
| **REMOVE** | Owner | Deletes the listing and hands the remaining stock back to you |
| **SALES** (sidebar) | Owner | The shop's newest 100 trades since 1.0.18 — when, what, how many, who and the coins — with what it earned and paid out over the last 7 days. Trades are kept for `history.keepDays` (40) days |
| **BUY** | Anyone else | One operation, or eight with shift. You pay `buy price × operations` and receive `per-op × operations` items; the owner's wallet is credited |
| **SELL** | Anyone else | Your items are taken first, then the **owner's wallet** pays you. A broke owner's shop refuses the sale |
| Break the block | Owner, or staff with `economy_ld.admin.shop.break` | Deletes the shop and its listings and hands the remaining stock to the owner — into their inventory when online, by mail for the rest or when offline. The block drops itself |

Prices are per operation, not per item: a listing at 10 LC with per-op 16 sells sixteen items for 10 LC.
A price of 0 turns that direction off; a buy cap of 0 means no cap on a player shop. Setting both prices to
0 is refused. Every click is all or nothing — a shift-click for eight operations that the stock, your
balance, the owner's wallet, the buy cap or your daily limit cannot cover in full is refused outright rather
than filled partly.

**Daily sell limits.** A sell listing's *daily limit* is how many of the item each player may sell to it per
**shop day** (0 = no limit on a player shop). The shop day starts at `shop.dailyResetTime` in
`shop.dailyResetZone` — 05:00 Kyiv by default, with the daily restart — and the listing shows the opener's
count under its sell price ("Today: 12 / 64"). Counts are stored per player in the database, so a restart or a
relog changes nothing; a player shop's buy cap and the owner's wallet still apply on top. Each shop's title
names its owner ("Mushroom's Wares"; admin shops read "Server Wares").

Listings match items **exactly, components included**. A renamed, enchanted or damaged copy of the listed
item cannot be restocked into it, cannot be sold into it, and is not counted in the restock dialog.

Shops protect themselves:

- **Only the owner can break a shop.** Anyone else gets "Only this shop's owner can break it." and the block
  stays. Staff with `economy_ld.admin.shop.break` (op 2) can break any shop; the stock still goes to its
  owner. A shop with no owner yet can be broken by anyone.
- **Explosions and withers can't destroy shops.** Shop and admin shop blocks have bedrock's blast
  resistance and are in the `minecraft:wither_immune` and `minecraft:dragon_immune` tags.
- **Stock is never lost.** However the block goes — a staff member, `/setblock`, another mod's machine —
  the shop and its listings are deleted in one database transaction and the stock is returned: into the
  owner's inventory when they are online, and as a *Shop removed* mail for whatever does not fit or when
  they are offline. Nothing is dropped on the ground.

Nothing limits how many shop blocks one player may place — the per-player cap that exists for auctions has
no shop equivalent.

## Admin shops

An **Admin Shop Block** browses exactly like a player shop; the "SERVER SHOP" tag and `OWNER · Server` line in
its header, the `∞` stock column and the missing RESTOCK, TAKE and SALES buttons tell it apart.
It has no owner, its stock is infinite, money players pay into it is destroyed, and money it pays out is
created — a faucet and a sink, with no tax or budget setting of its own.

| | Player shop | Admin shop |
|---|---|---|
| Placing it | Anyone with the item | `economy_ld.admin.shop.place` (op 2) — without it the block breaks again and **the item is lost**, since the block never drops |
| Managing listings | The owner only | `economy_ld.admin.shop.manage` **and** admin mode on |
| Stock | Real, starts at 0, restocked by hand | Infinite, shown as `∞`; the RESTOCK button is hidden |
| Buy money goes | To the owner's wallet | Nowhere — removed from the economy |
| Sell money comes from | The owner's wallet | Nothing — created |
| How much it will buy | Until `stock + items` passes the buy cap (no cap = unlimited), and up to each player's daily limit when one is set | Up to each player's **daily limit** per listing, renewed every shop day — no limit means it buys nothing — and up to the global `shop.adminSellDailyCoins` per player |
| Drops when broken | Itself | Nothing, deliberately — a staff-placed block should not be pocketed and re-placed with someone else's listings inside it |

Admin mode is a per-session switch: `/eco adminmode` toggles it on and off — "Admin mode: ON — you can now
manage admin shops." / "OFF — back to buyer view." — and it is **cleared every time you disconnect**.
Without it an operator opening an admin shop just gets the buyer's view with no explanation.

Give an admin shop's sell listings a daily limit: one without buys **nothing** and answers every sale with
"NOT BUYING" (the form says so in its preview). Admin shops have no buy cap field — they hold no stock.
On top of the per-listing limits, `shop.adminSellDailyCoins` caps the coins one player may earn per shop day
from all admin shops together (0 = no cap); the LuckPerms meta `economy_ld.shop_daily_sell_coins` replaces it
per group or player (`/lp group prime meta set economy_ld.shop_daily_sell_coins 20000`). When a cap is set, the
admin shop shows the opener's total above its listings.

Upgrading from 1.0.3: the buy cap of an admin shop's sell listing used to be spent down and never refill. On
the first start of 1.0.4 what was left of each cap becomes that listing's daily limit (a cap already at 0 leaves
the listing not buying) — review the numbers in the EDIT form.

Admin shops are protected like player shops, and only staff with `economy_ld.admin.shop.break` can break
one. Since the block never drops, a broken admin shop cannot be put back — you re-`/give` it and re-enter
the listings.

## The auction house

One global market shared by the whole server. `/ah`, or right-click an **Auction Block** — which of the two
works is the `auction.accessMode` setting.

**Listing.** Pick an item from your inventory, set a start price, an optional buyout, a quantity and a
duration of 1, 6, 24 or 48 hours. The items leave your inventory and the **listing fee is charged from your
wallet immediately** — `max(start price, buyout) × listingFeePercent / 100`, 5% by default (the start price alone
before 1.0.14). The fee is never refunded,
not on a cancel and not on an unsold expiry, so relisting is a genuine coin sink.

Prices are for the **whole lot**, not per item: 64 items at a start price of 100 sell all 64 for 100 LC,
and the fee is 5% of that one price however many items are in the lot.

**Bidding.** A new auction's current bid already equals its start price, so the first bid has to beat it —
a "starting bid 100" auction cannot be bought for exactly 100 except through a buyout. There is no
percentage increment; one coin more is a legal bid. Your bid is taken from your wallet and held the moment
it lands, and being outbid puts your old bid straight back into your wallet, not into mail. A seller
can neither bid on nor buy out their own listing.

**Anti-snipe.** A bid landing in the last `antiSnipeWindowSeconds` (60 by default) pushes the end time to
`now + max(window, extension)` — two more minutes with the defaults. Set the window to 0 to turn it off.

**Buyout** ends the auction at once: the seller is paid `buyout − tax` **straight into their wallet**, any
standing bidder is refunded to their wallet, and the item is mailed to the buyer. A bid at or above the
buyout price is a buyout: the bidder pays the buyout price, not their bid, and the auction ends. Buyout works
only while the auction is running — an auction past its end time belongs to its high bidder even in the
second before settlement picks it up.

**Expiry** is settled server-side. With no bids, the item is mailed back to the seller. With a winning
bid, the item is mailed to the winner and the seller's `winning bid − tax` is **mailed as coins** —
which means it can expire. That asymmetry between buyout and timed expiry is worth
knowing before you set a high tax. Auction clocks run on real-world time, not server uptime: everything
that would have ended during an outage ends the moment the server comes back.

**Canceling** works only while an auction has no bid at all. Once someone has bid, nobody can cancel it —
not the seller and not an operator with `economy_ld.admin.auction_cancel`. A canceled item is mailed back to
the seller like anything else. `/ah cancel <id>` needs at least 4 characters of the id, matches only your own
auctions (any auction for staff with `economy_ld.admin.auction_cancel`) and refuses an id that matches more
than one.

| Limit | Value |
|---|---|
| Quantity per listing | 2,304 (36 × 64), taken from the 36 main inventory slots only — worn armor and the off-hand are never listed or sold. Unstackable items always list as 1 |
| Price ceiling (start, buyout, bid) | 1,000,000,000,000 LC |
| Minimum start price | 1 LC |
| Minimum bid | Strictly above the current bid |
| Durations offered | 1 h / 6 h / 24 h / 48 h (the server accepts 60 seconds to 7 days) |
| Active listings per player | `auction.defaultMaxListingsPerPlayer` (10), or the LuckPerms meta `economy_ld.auction_max_listings` in its place, plus a per-player bonus; never below 1 |
| Listing fee | `auction.listingFeePercent` (5%) of the start price or the buyout, whichever is higher, charged at listing time |
| Sale tax | `auction.serverTaxPercent` (10%) of the sale, taken out of the seller's proceeds and destroyed |
| Settlement | Checked every second; each pass keeps draining in transactions of 50 until nothing expired is left, so a server that was offline settles its whole backlog at once on restart |

When [BusyLib](https://github.com/ledokua/BusyLib) is installed, listing an item is blocked while it
reports you are in a duel, dungeon, raid or mob arena. Bidding, buyout and canceling are never blocked,
and without BusyLib nothing is.

## Mail

Everything Economy_LD owes a player arrives as a **mail**, and other mods' rewards do too: players read
and claim it in [Eden_LD](../Eden_LD)'s Mail tab (Economy_LD has no mail screen of its own). A mail has
a kind, a sender, a title and text, any number of items, coins, **extras** (other mods' attachments, such as
Eden_LD's wardrobe unlocks — see below), and an expiry; staff can write their own in Eden_LD's Moderation window.

> **Mail is deleted when it expires.** Unclaimed coins in mail to named players are paid to their wallets
> first (logged as `MAIL_EXPIRED`). Unclaimed items in mail to named players are deleted with it, but since
> 1.0.14 a copy is kept in `expired_mail_items` and each mail is logged in the server log: staff list them with
> `/eco expired <player>` and mail them all back with `/eco expired <player> restore`. Coins and items in mail
> to all players go with the mail. Automatic mail stays `mail.systemExpiryDays` (7) days, staff mail up to
> `mail.maxExpiryDays` (30). The clock is real-world time, not server uptime.

| What arrives by mail | Title |
|---|---|
| An auction you won / bought out | Auction: won / Auction: bought |
| Your payout from a timed-out sale | Auction: sold |
| Your item back from an unsold / canceled auction | Auction: expired / Auction: cancelled |
| A `/pay` that arrived while you were offline | Payment from `<player>` |
| Coins a failed deposit gave back | Returned coins |
| Stock from a removed shop that did not fit in your inventory, or arrived while you were offline | Shop removed |
| Duels_LD and Arenas_LD rewards | Duel won, Duel draw, Dungeon reward, Raid reward, Arena reward |
| Items from your expired mail that staff sent back (`/eco expired … restore`) | Items from expired mail |
| Anything another mod delivers without a known reason | Reward |

Deliveries a player gets in the same server tick for the same topic become **one** mail — a dungeon run's
loot and its coin reward arrive together. A delivery that needs more than 36 stacks is split over several
mails, so every mail fits an empty inventory. **Claiming** gives the items only when they all fit in your
inventory (else nothing changes); coins go straight to your wallet. A claim is recorded before anything is
handed over, so it can never pay twice.

**Extras** (1.0.8) are things another mod hands out — Eden_LD mails hub themes, profile backgrounds and titles this
way. Economy_LD only stores them; the mod that owns their type gives them. Claiming is **all or nothing**: every extra
is checked first, and when one can't be taken now (its mod isn't installed, or it refuses — e.g. your wardrobe can't
be saved), nothing is given and the mail stays, with the reason. Something you already own counts as claimed. Claim
all skips such mails and takes the rest. A mail still holding claimable extras can't be deleted. An extra that can
never be claimed (its mod was removed, or it names something deleted since) doesn't hold up the rest: claiming hands
out the other parts and keeps it in a new *Undelivered attachments* mail, and a mail holding only such extras can be
deleted. Extras that couldn't be handed over after a claim come back the same way, lasting `mail.maxExpiryDays`.

> **Don't roll Economy_LD back below 1.0.8 once mail with extras was sent.** Older versions don't read extras: a mail
> holding only extras looks empty and can be deleted unclaimed, and one claimed there for its items loses its extras.
> If you must roll back, recall those mails first (`SELECT id FROM mail WHERE extras <> ''`).

Items are never handed to a player who is gone. When a step waits on the database — a shop purchase, a
refunded sale or listing, a mail claim — and the player logged out or died meanwhile, the items arrive as an
*Undelivered items* mail instead.

Storage: four tables in `economy_ld.db` — `mail` (one row per mail; its extras as JSON in the `extras` column,
added on start to databases from before 1.0.8), `mail_items` (its items),
`mail_status` (per player: read, claimed, deleted) and `expired_mail_items` (items of expired mail, kept for
`/eco expired`; restored rows stay, marked with the time). A mail to **all players** is stored once; players who
join later still get it until it expires. The old `pending_deliveries` table is dropped on start.

## The screens

Three screens, all drawn on VectorLib canvases at the player's own GUI scale: the shop browser, the
auction house and the money bag. Each is a centered panel that grows with the window up to a design
size (about 800 × 460 for the auction house) and scales down as a whole when the window is smaller than
its minimum, so columns never slide over each other. Tables build only the rows in view, so a market with
thousands of auctions opens as fast as one with ten.
None of them pause the game, so in single player and on LAN the world keeps ticking — and mobs keep
hitting you — while a screen is open.

| Screen | Open it with | On it |
|---|---|---|
| Shop | Right-click a Shop or Admin Shop Block | Category sidebar, search, sort by name/buy/sell/stock, BUY / SELL, or EDIT / RESTOCK / REMOVE as the owner |
| Auction House | Right-click an Auction Block, or `/ah` | Category sidebar, ALL / MY BIDS / MY LISTINGS tabs, search, sort by time/price/name, select a row then BID, BUY NOW or CANCEL from the bottom bar |
| Money Bag | Right-click a money bag in your hand | Take 1, 10 or a stack of each coin, TAKE ALL, DEPOSIT |

**Search** is the same in both browsers: space-separated tokens that must all match. A bare word matches
the item's name or id, `@mod` matches the namespace, `#tag` matches an item tag —
`@minecraft #swords diamond`.

The **category sidebar** holds All, Spells, Accessories, Relics, Weapons, Tools, Armor, Potions, Food, Blocks,
Enchanted and Miscellaneous. Every category but All and Miscellaneous has an item tag,
`economy_ld:auction_category/<name>` (`spells`, `accessories`, `relics`, `weapons`, `tools`, `armor`,
`potions`, `food`, `blocks`, `enchanted`), so a datapack can add items to one without a rebuild. An item sits in
exactly one category: the first, in sidebar order, whose tag holds it; failing that, the first whose built-in
check matches (swords, bows, crossbows, tridents and maces are weapons; diggers, fishing rods, shears and flint
and steel are tools; armor, elytra and shields are armor; potion items are potions; anything with a food
component is food; block items are blocks); failing that, Miscellaneous. Spells, Accessories and Relics come
first, so a relic sword is a relic. **Enchanted** is a filter across the rest: every enchanted item, enchanted
book, and whatever its tag holds — an enchanted sword shows under both Weapons and Enchanted.

| Default tag | Holds (each entry optional, so a missing mod is skipped) |
|---|---|
| `spells` | `spell_engine:spell_scroll`, `spell_engine:spell_book` |
| `accessories` | `#trinkets:hand/ring`, `#trinkets:offhand/ring`, `#trinkets:chest/necklace`, `#jewelry:rings`, `#jewelry:necklaces` |
| `relics` | `#trinkets:relic/trinket`, `#loot_n_explore:relics`, `#relics_rpgs:all` |
| `potions` | `potions_ld:healing_potion_1` … `healing_potion_6` |
| the others | empty — the built-in checks above do the work |

To add items, put `data/economy_ld/tags/item/auction_category/<name>.json` with `"replace": false` in a
datapack and `/reload`; players see the change the next time they open the screen.

The bid field in the auction house is seeded with `current bid + 1` when you select a row, and **BID sends
immediately with no confirmation** — only BUY NOW asks first. Small windows and high GUI scales never hide
anything: when the window is narrower than the full layout (740 wide for the shop, 660 for the auction
house), the whole screen is drawn smaller instead, so the sidebar, the balance and every column stay on
screen.

**Feedback** arrives as toasts in the bottom-right corner, lifted above the hunger and air rows, 160 wide
and taller when the text is long, drawn by one HUD overlay rather than by the screens — so a purchase
confirmation still appears after you close the shop, and results that arrive while you are walking around
are not lost. Identical messages merge into one toast with `×N`, at most four are visible (fewer if the
window is short), warnings and errors stay 6 seconds and everything else 4, and new ones wait while the
pause menu or a loading screen is up. The ✕ in a toast's corner closes it early; it can be clicked
whenever the cursor is free — with any screen open, chat included — but not while you are walking around.
Events you might otherwise miss (outbid, sold, an admin cancel) also send a chat line. A
client that cannot receive the toast channel gets the same text as chat instead.

| Input | Where | What it does |
|---|---|---|
| Escape | Any screen | Unfocuses a text field, else closes the top dialog, else closes the screen |
| E | Auction house | Closes the screen, unless a text field has focus. Hardcoded to E, not your bound inventory key |
| Inventory key | Shop | Closes the screen (it is a real container screen) |
| Tab / Shift+Tab | Any screen | Next / previous widget |
| Shift + BUY or SELL | Shop rows | Eight operations instead of one |
| Mouse wheel | Tables | Scrolls; over the restock field it steps by 16 |
| Gear button | Any screen | Switches between the parchment and the vanilla theme. It rebuilds the screen, so any open dialog closes, though the scroll position is kept. The choice is saved per player in `config/economy_ld-client.json` (`"theme": "parchment"` or `"vanilla"`), so every screen and toast opens on it, after a restart too |

## Commands

`/balance` (your own), `/baltop`, `/pay`, `/withdraw`, `/deposit`, `/ah list`, `/ah bids` and
`/ah cancel` are open to every player. `/balance <player>` needs `economy_ld.balance.others`; `/ah` needs
`economy_ld.auction.remote` when `accessMode` is `block`; everything under `/eco`, plus
`/ah bonus_listing_limit`, is gated by a [permission node](#permissions). There are no aliases — no
`/bal`, `/money` or `/auction`.

```
/balance                                     your balance
/balance <player>                            another player's balance (online players only)
/baltop [1-25]                               richest players, default 10
/pay <player> <amount>                       pay an online player instantly, or an offline one by mail
/withdraw <amount>                           take money out of your wallet as coins
/deposit                                     deposit every coin you carry into your wallet

/ah                                          open the auction house
/ah list                                     your active listings, with their 8-character ids
/ah bids                                     auctions where you are the highest bidder
/ah cancel <id>                              cancel a bid-free listing by the id from /ah list (4+ characters)

/eco give <targets> <amount>                 add coins — a name (online or offline) or a selector such as @a
/eco take <player> <amount>                  remove coins, by name — works on an offline player who has a wallet
/eco set <targets> <amount>                  set a balance outright, same targets as give (0 is allowed)
/eco balance <player>                        read a balance by name, offline included
/eco adminmode                               toggle admin-shop management for yourself — cleared on disconnect
/eco history <player> [1-50]                 recent transactions, default 10
/eco expired <player>                        items of their expired mail that can be mailed back (newest 20)
/eco expired <player> restore                mail all of them back, one mail per expired mail
/eco reload                                  re-read config/economy_ld.json (not the database)
/ah bonus_listing_limit <player> add <n>     grant extra auction slots
/ah bonus_listing_limit <player> remove <n>  take them away
/ah bonus_listing_limit <player> set <n>     set the bonus outright
/ah bonus_listing_limit <player> get         report bonus, effective limit and the base (meta or config)
```

`<amount>` is 1 or more everywhere except `/eco set`, which accepts 0 — there is no negative amount, so
`/eco set <player> 0` is the only way to zero a wallet. `/eco adminmode` is the one subcommand the console
cannot run.

## Permissions

With **LuckPerms** installed, a node set for a player (directly or through a group) decides: `true`
grants it without op, `false` takes it away — from an operator too. While a node is **unset**, the op level
below still applies, so operators keep everything without any LuckPerms setup. The console, command blocks
and RCON always use the op level. A change applies live: the player's command list is resent.

| Node | Op fallback | What it gates |
|---|---|---|
| `economy_ld.balance.others` | 0 — everyone | `/balance <player>` |
| `economy_ld.admin.give` | 2 | `/eco give` |
| `economy_ld.admin.take` | 2 | `/eco take` |
| `economy_ld.admin.set` | 2 | `/eco set` |
| `economy_ld.admin.balance` | 2 | `/eco balance` |
| `economy_ld.admin.adminmode` | 2 | `/eco adminmode` |
| `economy_ld.admin.history` | 2 | `/eco history` |
| `economy_ld.admin.expired` | 2 | `/eco expired` |
| `economy_ld.admin.reload` | 2 | `/eco reload` |
| `economy_ld.admin.auction_limit` | 2 | `/ah bonus_listing_limit` |
| `economy_ld.admin.auction_cancel` | 2 | Canceling someone else's auction, by command or from the screen |
| `economy_ld.auction.remote` | 2 | `/ah` while `accessMode` is `block` — a VIP or staff perk |
| `economy_ld.admin.shop.place` | 2 | Placing an Admin Shop Block |
| `economy_ld.admin.shop.break` | 2 | Breaking someone else's shop, or any admin shop |
| `economy_ld.admin.shop.manage` | 2 | Managing an admin shop (admin mode must also be on) |

`economy_ld.balance.others` falls back to op level 0, so everyone can look up everyone's balance until
you set it `false` for a group (`/lp group default permission set economy_ld.balance.others false`).
`economy_ld.admin.*` covers every admin node.

## Config

`config/economy_ld.json`, created with defaults on first start. The file is **rewritten on every load**, so
comments and hand-added keys do not survive, and out-of-range numbers are silently clamped and written back
(percentages to 0–100, anti-snipe seconds to 0–3600). `/eco reload` re-reads the file; `sqlite.file` is
only read when a server starts. Keys from older versions (`storageType`, the `mariadb` block) are dropped
on the next load.

| Key | Default | What it does |
|---|---|---|
| `sqlite.file` | `"economy_ld.db"` | A relative path is resolved against the server root (a single-player world: its save folder), not `config/`. **Restart required** |
| `currency.name` | `"LC"` | Nothing reads it |
| `currency.symbol` | `"LC"` | Appended to amounts in command replies and the FTB Quests reward label. Screens, toasts and coin tooltips draw the gold coin |
| `auction.listingFeePercent` | `5` | Percent of the start price, charged at listing time. 0 = free listings |
| `auction.serverTaxPercent` | `10` | Percent of every completed sale, taken from the seller and destroyed |
| `auction.defaultMaxListingsPerPlayer` | `10` | Base cap on active listings. Cannot be set below 1. The LuckPerms meta `economy_ld.auction_max_listings` replaces it per group or player (`/lp group prime meta set economy_ld.auction_max_listings 25`); `/ah bonus_listing_limit` grants add on top. An offline player's meta can't be read, so `get` on them shows this value |
| `auction.buyoutEnabled` | `true` | When false, **new** listings get no buyout. Existing buyouts keep working and the field stays in the form |
| `auction.accessMode` | `"both"` | `command` = `/ah` only, the block is dead; `block` = `/ah` needs `economy_ld.auction.remote`, while `/ah list`, `bids` and `cancel` stay open to everyone; `both` = no restriction |
| `auction.antiSnipeWindowSeconds` | `60` | A bid inside this window extends the auction. 0 disables anti-snipe |
| `auction.antiSnipeExtensionSeconds` | `120` | New end time is `now + max(window, extension)`. Setting it below the window does nothing |
| `auction.maxListingItemBytes` | `65536` | Largest item that can be auctioned, as its saved data in bytes (1024–262144) |
| `mail.maxItems` | `12` | Item slots a staff mail (Eden_LD's Moderation window) may carry, 1–36 so it can always be claimed |
| `mail.maxExpiryDays` | `30` | The longest a staff mail may stay before it's deleted |
| `mail.systemExpiryDays` | `7` | How long automatic mail (rewards, auction results, payments) stays |
| `shop.dailyResetTime` | `"05:00"` | When the shop day starts; daily sell limits reset then. An unreadable time falls back to the default |
| `shop.dailyResetZone` | `"Europe/Kyiv"` | Time zone of the reset time (an IANA id) |
| `shop.adminSellDailyCoins` | `0` | Most coins one player may earn per shop day selling to admin shops, all together. 0 = no cap. The LuckPerms meta `economy_ld.shop_daily_sell_coins` replaces it per group or player (read while they're online) |
| `shop.maxListingsPerShop` | `48` | Most listings one shop may hold (1–256). A shop sends all its listings to a visitor in one packet, so this and the next key keep it under the network limit. Shops already above it keep their listings but can't add more |
| `shop.maxListingItemBytes` | `16384` | Largest item a listing may hold, as its saved data in bytes (1024–32000); heavy books and lore are refused |
| `history.keepDays` | `40` | How long transactions (`/eco history`) and shop sales are kept, in days (7–3650). Older rows are **deleted for good** at every server start and once a day. 0 keeps everything |

Percentages use integer division, so they round down to nothing on small amounts: at the default 5% fee,
anything listed under 20 LC is listed free.

A malformed config stops the server at startup with an error naming the file and the JSON problem; the
broken file is never overwritten with defaults. `/eco reload` with a malformed file keeps the config already
running and shows the error. A missing file is still created with defaults.

## Storage and backups

Everything except a shop block's own id, owner UUID and admin flag lives in the database — balances, shops,
listings, auctions, bids, mail and the transaction log. Thirteen tables are created on first start (the old `pending_deliveries` inbox table is dropped), and
columns added by later versions are patched in automatically, so upgrading the mod needs no manual SQL.

The data lives in one SQLite file, `<game directory>/economy_ld.db` — the server root on a dedicated server,
`.minecraft` in single player. The driver is bundled, so there is nothing to install; it is also why the jar
is around 15 MB, since it carries native binaries for every platform. MariaDB support was removed in 1.0.

- **Back up the database and the world together.** A shop block stores its shop id, owner and admin flag;
  the prices and stock are in the database. The database is tied to the installation, not to the world, so
  swapping in a new world keeps every balance and auction and strands every shop block, and restoring an
  old world onto the current database does the same. With SQLite the backup is the `.db` file, copied with
  the server stopped.
- **WAL mode (since 1.0.14).** The database runs in SQLite's WAL mode on one connection that stays open: recent
  writes sit in `economy_ld.db-wal` (with `economy_ld.db-shm`) until SQLite folds them into the `.db`, and a clean
  stop folds everything back and removes both files. A copy taken while the server runs must include all three
  files; with the server stopped the `.db` alone is enough. After a crash, keep the `-wal` file next to the `.db`:
  SQLite replays it on the next start.
  - *Upgrading from 1.0.13 or older:* the first start switches the existing `economy_ld.db` to WAL in place; no data is
    rewritten or moved, and the setting is stored in the file, so it stays in WAL from then on. The same start adds the
    empty `expired_mail_items` table.
  - *Going back to 1.0.13:* stop the server normally (so `-wal` is folded back and removed), then swap the jar. 1.0.13
    reads a WAL database as it is. The `expired_mail_items` table stays and is ignored, so items kept there can be
    restored again after a later upgrade; while 1.0.13 runs, expiring mail loses its items without a copy. To leave
    WAL as well, run `PRAGMA journal_mode = DELETE;` on the stopped database (e.g. `sqlite3 economy_ld.db`).
- **Back up before every mod update.** Schema changes are applied in place on first start, with no version
  marker and no rollback; downgrading to an older jar is only safe from a backup taken beforehand.
- **Old transactions are deleted (since 1.0.18).** Rows of `transactions` and `shop_sales` older than
  `history.keepDays` (40) days go at server start and once a day, and the log says how many. It can't be undone:
  the first start of 1.0.18 deletes everything older, so copy the database first, or set
  `"history": {"keepDays": 0}` in `config/economy_ld.json` before that start.
  - *Switch it off:* `history.keepDays` = 0 keeps everything. Set it before the start; for a running server, change it
    and run `/eco reload`.
  - *Count first:* run this on a copy of the database (a copy taken from a running server needs its `-wal` and `-shm`
    files beside it), for example with `sqlite3 economy_ld-copy.db`. Replace 40 with your `history.keepDays`. The
    count grows a little until the start, as more rows pass the limit.

    ```sql
    SELECT COUNT(*) AS will_go, (SELECT COUNT(*) FROM transactions) AS all_rows,
           date(MIN(timestamp), 'unixepoch') AS oldest
    FROM transactions WHERE timestamp < strftime('%s', 'now') - 40 * 86400;
    ```

    From 1.0.18 on, the same query with `shop_sales` in place of `transactions` (both times) counts the shop trades;
    before that the table doesn't exist.
  - *Deleted:* old rows of `transactions` (every type) and `shop_sales`, and nothing else. `/eco history`, a shop's
    SALES window and Eden_LD's player page show what is left; the first two always go back equally far.
  - *Never deleted by it:* balances, shops, listings and stock, auctions (finished ones too), mail and its items,
    expired mail items that `/eco expired` can restore, daily sell counts, auction bonuses and payment ids. Open
    Duels_LD wagers are in Duels_LD's own file.
  - *Wrong values:* 0 or a negative number deletes nothing, 1–6 count as 7, more than 3650 counts as 3650. Anything
    that isn't a whole number (`"forty"`, `40.5`, `null`) deletes nothing either: the server starts normally, logs an
    ERROR with the key and the value (twice per start, once per `/eco reload`), and leaves the value in the file to be fixed.
    This is special to this key. A wrong value of another key, or a file that isn't valid JSON (a missing comma or
    quote), still stops the server at startup, as described under the config table.
  - *Load:* it runs on the database thread in batches of 2,000 rows per table, and payments run between the batches;
    the server thread never waits for it.
  - *Duels_LD before 1.19* finds an interrupted wager payment by its row in this log. If one stayed unsettled for
    longer than `history.keepDays`, it would look as if the coins were never taken and wouldn't be refunded. Duels_LD
    looks within minutes, so settle anything `/duel wager settle` still holds. 1.19 and newer use payment ids and
    aren't affected.
- **`auctions` grows forever.** It keeps every sold, expired and canceled row, because settlement only flips a
  status column. Indexes on listings by shop, auctions by status and end time, and transactions by player keep the
  lookups fast. Removing a shop
  deletes its listings in the same transaction (foreign keys are also enforced since 1.0.10).
- **A wallet holds at most 10^15 LC.** Credits stop there, and a single `/eco give`, `/eco set` or quest
  reward above it is refused — far beyond any real economy, but it keeps the arithmetic from overflowing.
- **A database it cannot open is fatal at startup.** An unwritable `sqlite.file` path stops the server
  while it starts rather than running with the economy switched off.
- **Each single-player world has its own economy.** The database opens when a world's server starts and
  closes when it stops, so a client that only joins servers never creates one. In single player a relative
  `sqlite.file` is resolved against the world's save folder (since 1.0.12; an older shared
  `.minecraft/economy_ld.db` is not moved), so copying a save carries its economy with it.

**To reset the economy**, stop the server, delete or replace `economy_ld.db` and start again. There is no
in-game command for it. Every shop block left in the world keeps a shop id that now
matches no row, and every restocked shop item, every in-flight auction item and every unclaimed mail
delivery is destroyed with the database, since those exist nowhere else. Have owners empty their shops
with REMOVE first.

**To remove the mod cleanly**, announce a deadline; let every auction finish or be canceled *first*, since
settling one sends mail; then have players claim their mail; break the shop blocks so their stock
is mailed back, and have owners claim that too; stop the server; take a world and database backup; then delete
the jar. `config/economy_ld.json` and `economy_ld.db` are left behind for you to delete. Pulling the jar
without that wind-down strands every auctioned item, every unclaimed delivery and all shop stock — they
exist only as rows in the database, and nobody can reach them again unless you reinstall the mod against
that same database.

## File locations

| What | Where |
|---|---|
| Config | `config/economy_ld.json` |
| Client settings | `config/economy_ld-client.json` on each player's own game — the screen theme |
| SQLite database | `economy_ld.db` (the `sqlite.file` key) — in the server root, or in the world's save folder in single player |
| Shop ownership | The shop block's own NBT — its shop id, owner and admin flag |
| Everything else | The database: `wallets`, `shops`, `shop_listings`, `auctions`, `pending_deliveries`, `player_auction_limits`, `transactions`, `shop_sales`, `payment_ids` |
| Languages | English and Ukrainian, bundled |

## Troubleshooting

| What you see | What it is |
|---|---|
| Listing an auction goes through during a duel or dungeon | BusyLib is not installed. It is optional, and the combat lock-out only exists with it — get it from [its repository](https://github.com/ledokua/BusyLib) |
| A player is kicked at login with an *unknown registry entries* screen | They do not have Economy_LD installed. It is required on the client, not just the server |
| The shop and auction blocks cannot be crafted | They have no recipe. Take them from the **Economy LD** creative tab, or use `/give economy_ld:shop_block`, `admin_shop_block`, `auction_block` |
| `/withdraw` says there is not enough inventory space | The coins must fit in your 36 main slots before anything is taken. Free some slots, or withdraw a smaller amount |
| Every `/eco` command is denied although you are op | LuckPerms is installed and the `economy_ld.*` nodes are not granted. Op level no longer applies to players |
| *Player 'X' has never joined this server* for someone who has | They last joined before this version and have no wallet row yet; it is created at their next login |
| Feedback arrives as chat lines instead of toasts | That client cannot receive the toast channel — usually a version mismatch between client and server |
| An auction sits at *ENDED* and never settles | ENDED is drawn client-side the moment the timer runs out; open screens are updated once the expiry pass settles it, within a few seconds. If it stays, the expiry pass is skipping it — check the log: an auction whose item can no longer be read (its mod was removed) is left active and logged rather than settled |
| Items disappeared from a player's mail | The mail expired (`mail.systemExpiryDays`, 7 days for automatic mail), counted in real-world time including any downtime. Deleted mail cannot be recovered |
| A shop lost all its stock | Someone broke the block — or blew it up — while the owner was offline. There is no block protection here |
| `/eco reload` reports success but nothing changed | Reload re-reads the config only — database settings need a restart. A file that fails to parse is reported and the running config is kept |

## Known limits

An honest list of the sharp edges in this version:

- **Expired mail is deleted** with its unclaimed items, on real-world time, so server downtime counts
  against it (its coins go to the wallet). Players need Eden_LD to read and claim mail.
- **Coin payouts through the old `give` / `take` (without a type) are not logged.** Mods that switch to the
  logged overloads (1.0.9) show up in `/eco history`; until each one does, its payouts leave no trace there.
- **An auction with a bid can never be canceled**, by anyone, including operators.
- **Admin shops have no budget or tax.** Money paid to one is destroyed and money paid out is created.
- **Timed-out auction payouts are mailed to the seller**, where they can expire; buyouts pay the wallet.
- **Players see only their shops' history.** The SALES window covers trades at their own player shops; the rest of
  the log (`/eco history`) is operator-only.
- **Nothing is ever cleaned up for a player who leaves for good.** Their wallet, shops, listings, auctions
  and mail persists, and their shop blocks keep trading into a wallet nobody will spend.
- **`currency.symbol` only reaches command replies and the FTB Quests reward label.** Everything drawn on
  the client — screens, toasts, coin tooltips — shows the gold coin.
- **Economy actions are rate-limited** to one shop, one auction and one purse action per player per 100 ms;
  faster packets are dropped. An auction action resends the whole market to everyone who has the auction
  house open (not to players who don't).
- **Auction actions need the auction house open**, opened where `accessMode` allows. In `block` mode a player
  without `economy_ld.auction.remote` must stay within 8 blocks of the Auction Block they used. A client older
  than 1.0.11 doesn't report closing the screen, so it keeps getting market updates until it leaves.
- **Items from a removed mod stay put.** A mail or expired auction holding an item that can no longer be read
  is left unclaimed or unsettled and logged, so its coins don't move without it. Such auctions are hidden from
  the market but still count toward the seller's listing limit.
- **Shutdown waits for economy work.** When the server stops, new economy actions are refused (with a toast)
  and the server waits up to 15 seconds for purchases, claims and refunds already under way to finish.
- **Shop purchases that don't fit are mailed.** A bulk buy, TAKE or refund puts what fits in the inventory
  and mails the rest; nothing is dropped on the ground.
- `currency.name` changes nothing; screen wording, such as a shop's "<owner>'s Wares" title, lives in the
  language file.

## What it does not do

No chest shops or sign shops — trading happens at the mod's own blocks. No bank, interest, loans or ATM.
No shop rent or upkeep. No per-world or per-dimension economies: one balance per
player per server (or per single-player world). And no bridge to any other economy mod or shared economy API — the only
integration surface is this mod's own manager, so running it alongside another economy mod gives players
two unrelated balances.

## Compatibility

| Mod | Required | What it does |
|---|---|---|
| Fabric API | yes | Commands, networking, lifecycle and tick events. Built against 0.116.11+1.21.1 |
| [VectorLib](../VectorLib) ≥ 0.2.6 | yes | Every screen, dialog and toast. **Bundled in the jar** — nothing to install |
| [BusyLib](https://github.com/ledokua/BusyLib) | optional | The shared "player is busy" flag that blocks auction listing during a duel, dungeon, raid or mob arena. **Not bundled** — install it separately. Without it those actions are simply never blocked |
| [LuckPerms](https://luckperms.net) | optional | Real permission nodes instead of op levels. See [Permissions](#permissions) |
| [FTB Quests](https://modrinth.com/mod/ftb-quests) | optional | Adds the reward type **Economy_LD Currency** (`economy_ld:currency`): pick it in the quest editor, set *Currency Amount*, and claiming pays the player's wallet directly. Built against FTB Quests 2101.1.24 and FTB Library 2101.1.31 |
| [NPCs_LD](../NPCs_LD) | optional | Dialog conditions `economy_ld:balance` and `economy_ld:bought`, and a give / take / set balance action |
| [Duels_LD](../Duels_LD) | optional | Currency rewards for matchmade battles, mailed |
| [Arenas_LD](../Arenas_LD) | optional | Currency for dungeon, raid and arena runs, and mail as the destination for loot that does not fit or whose owner is offline |
| [Eden_LD](../Eden_LD) | recommended | The Mail tab where players read and claim mail, and the Moderation window where staff write it. Without it mail is still stored (and expires) but nobody can open it. With Eden_LD 1.3.134 or newer, gear in the shop and auction screens shows Eden_LD's level badge ("Lv. N" in its tier color; Eden_LD's Settings → Appearance turns it off) |

The mod uses **no mixins** — it patches no vanilla class, and can only collide with another mod through the
registry or its own network channels. The metadata accepts any version of Fabric API, LuckPerms, FTB Quests
and BusyLib, so a too-old copy of any of them loads cleanly and fails later instead of being caught at
startup.

Fabric only — there is no NeoForge build, so on NeoForge the integrations above find nothing to talk to.
Minecraft is pinned to exactly 1.21.1, Fabric Loader 0.19.3 or newer is required, and the mod runs on Java
21. Client and server must both have the mod — its blocks and menu type go through vanilla registry sync —
and should run the same build: the custom payloads carry no version field, so a mismatch fails at the
packet level rather than with a clear message.

## For developers

There is no entrypoint to implement. Everything another mod needs is one singleton, a few events, the mail
API (with its one registry, for mail extras) and one formatter:

```java
EconomyManager eco = EconomyManager.getInstance();   // throws until Economy_LD has initialized

eco.getBalance(uuid, username)                       // CompletableFuture<Long> — creates the wallet at 0
eco.getBalanceByUsername(name)                       // CompletableFuture<OptionalLong> — no wallet, no row created
eco.give(uuid, username, amount)                     // credit a wallet, online or not (not logged)
eco.take(uuid, username, amount)                     // CompletableFuture<Boolean> — false if funds are short (not logged)
eco.give(uuid, username, amount, "RAID_REWARD", "arenas_ld:void_blossom · nightmare · Lv 40")
                                                     // 1.0.9: credit + transactions row in one DB transaction
eco.take(uuid, username, amount, "WAGER", "duel stake") // 1.0.9: debit + row; false (no row) if funds are short
eco.give(uuid, username, amount, "DUEL_WIN", note, "duels:wager:<nonce>:give")  // 1.0.16: applied once per id
eco.take(uuid, username, amount, "WAGER", note, "duels:wager:<nonce>:take")     //   → CompletableFuture<PaymentResult>
eco.findPayment("duels:wager:<nonce>:give")          // CompletableFuture<Optional<PaymentRecord>>
eco.isPaymentApplied("duels:wager:<nonce>:give")     // CompletableFuture<Boolean>
eco.logTransaction(type, fromUuid, toUuid, amount, note) // a row on its own (no balance change)
eco.set(uuid, username, balance)
eco.transfer(fromUuid, fromName, toUuid, toName, amount)
eco.deliverCurrency(uuid, amount, "MY_MOD_REWARD")   // mail coins (one tick's deliveries share a mail)
eco.deliverItem(uuid, stack, quantity, "MY_MOD_REWARD")

// Full mail: title and text (per language, or lang keys), items, coins, expiry, recipients.
EconomyMail.send(MailDraft.builder(MailKind.REWARD, MailContent.translated("mymod.mail.title", "mymod.mail.body", List.of()))
        .sender("mymod.mail.sender", null).items(attachments).coins(250).expiresInDays(7).to(uuid).build());
EconomyMail.send(draft, "mymod:reward:<id>");      // 1.0.16: once per id → MailSendResult(mailId, alreadySent)
EconomyMail.list(uuid); EconomyMail.claim(player, id); EconomyMail.claimAll(player); EconomyMail.recall(id);
EconomyEvents.MAIL_CHANGED.add(player -> { … });      // someone's mail changed (null = everyone's)

// Mail extras (1.0.8): attach your own things to mail and hand them out when it's claimed.
EconomyMail.registerExtra("mymod:badge", new MailExtraHandler() {   // at mod init
    public Component canClaim(ServerPlayer p, String data) { return canStore(p) ? null : Component.literal("…"); }
    public Outcome claim(ServerPlayer p, String data) { return give(p, data) ? Outcome.GIVEN : Outcome.ALREADY_HAD; }
    public Component describe(String data) { return Component.literal("Badge " + data); }
});
MailDraft.builder(…).extra(new MailExtra("mymod:badge", "gold")).to(uuid).build();

EconomyEvents.PURCHASE.add((player, shopId, adminShop, item, count, price) -> { … });
EconomyEvents.COINS_MOVED.add(player -> { … });      // a coin deposit or withdrawal committed

// A wallet bar of your own (Eden_LD's Mail tab uses these): server thread, with Economy_LD's toasts.
CoinNetworking.withdraw(serverPlayer, amount);       // wallet → coins; refused when they don't fit
CoinNetworking.depositAll(serverPlayer);             // every coin and money bag carried → wallet
CurrencyFormatter.format(amount);                    // "1,250 LC", with the configured symbol
```

- **Every data call is asynchronous.** The wallet, shop, auction and delivery methods return a
  `CompletableFuture` executed on one database thread (`economy-ld-db`); never `.join()` from the server
  thread. Hop back with `server.execute(...)` before touching players or the world. The config and
  admin-mode getters are ordinary synchronous calls.
- **Mail extras.** `MailExtra(type, data)`: `type` is your namespaced id (≤ 64 characters), `data` anything your
  handler understands (≤ 512). The handler runs on the server thread and must be quick (no IO): `canClaim` returns
  null when the player can take it now — also when they already have it — else the reason they are shown;
  `claim` runs only after every extra of the mail said yes and the claim was recorded, and returns `GIVEN`,
  `ALREADY_HAD` or `FAILED` (Economy_LD then mails that extra back to the player as *Undelivered attachments*);
  `describe` names it for screens and logs (`EconomyMail.describe(extra)`). Override `permanentlyRefused(data)` (any
  thread, thread-safe state only) to say an extra can never be claimed — it then doesn't hold up the rest of its mail
  and a mail holding only such extras can be deleted; a type nobody registered counts as such too
  (`EconomyMail.permanentlyRefused(extra)`). Otherwise a refusal blocks the claim (`ClaimStatus.BLOCKED`,
  `ClaimResult.message()` says why) and the mail waits. `EconomyMail.claimRefusal(player, mail)` asks ahead. `Mail.extras()`,
  `SentMail.extras()` list them; `hasUnclaimed()` counts them.
- `MAIL_CHANGED` fires on the server thread, at most once per player per tick, when a mail arrives or is
  read, claimed, deleted or recalled (null: a mail to everyone).
- `PURCHASE` fires only on a shop purchase (not on sells, auctions or payments), it
  runs on the server thread after the transaction has committed, and it cannot cancel anything.
- `COINS_MOVED` fires on the server thread after a coin deposit or withdrawal has committed — from a
  right-click, a command or a wallet bar. It is not a general balance-changed event: shop, auction and
  `/pay` money does not fire it, so consumers that need a live balance otherwise keep their own cache.
- **Payment ids (1.0.16)** make a retry safe when you can't tell whether a payment went through (a timeout, an
  exception, a restart). The give/take overloads with a `paymentId` write the balance change, its `transactions` row
  and the id in one database transaction; `EconomyMail.send(draft, paymentId)` stores the mail and the id together.
  Calling again with the same id changes nothing: `ALREADY_APPLIED` (a mail: its first id, `alreadySent` true). A mail
  that reaches nobody (id -1) records nothing, like a refused take.
  `INSUFFICIENT_FUNDS` (take) records nothing, so a later retry is judged fresh. `CONFLICT`: the id is recorded for
  another player, amount, kind or type, and nothing changes; a mail with a give/take's id fails its future. A failed
  future means all or nothing was committed, so retrying with the same id is safe. Ids are 1–128 characters, one space
  for give, take and mail, namespaced by you (`"mymod:…"`), and kept forever in `payment_ids`.
  `findPayment(id)` returns a `PaymentRecord` (kind, player, amount asked, amount applied — a give can be clipped by
  the wallet cap — type, mail id or -1, time). All four types are in `net.ledok.economy_ld.api`.
- **Deliveries need a reason code.** It picks the mail's title and groups deliveries: `DUEL_WIN`,
  `DUEL_DRAW_REFUND`, `DUNGEON_*`, `RAID_*`, `ARENA_*` and `PLAYER_PAYMENT:<name>` have their own titles;
  anything else is a *Reward*, and a blank code becomes `EXTERNAL_DELIVERY`. `deliverItem` ignores the
  stack's own count — the `quantity` argument alone decides how many items are mailed.
- Reading a balance with `getBalance` **creates the wallet** at 0 as a side effect; `getBalanceByUsername`
  does not.
- **The database is open only while a server runs.** It opens on `SERVER_STARTING` and closes on
  `SERVER_STOPPED`; data calls outside that window throw `IllegalStateException`. `isRunning()` tells you
  which side of it you are on.
- `requireDatabase()` is public but internal — it can drive a balance below zero, which nothing else in the
  mod can do. Use `give` / `take` / `set` / `transfer`.
- There is no published Maven artifact. Consumers drop the built jar into their own `libs/` and compile
  against it with `modCompileOnly`, guarded at runtime by `FabricLoader.isModLoaded("economy_ld")`. For a
  dev run, add `modRuntimeOnly` on the same jar plus `runtimeOnly "org.xerial:sqlite-jdbc:3.49.1.0"` —
  Loom does not unpack the nested drivers out of a local file dependency, and the server otherwise dies
  with *No suitable driver found*.

**Screen parts for tutorials.** The shop screen names its parts for VectorLib's `Spotlight` (an NPCs_LD dialog
line's `highlight` field, its `part_shown` condition): `economy_ld:shop/balance` (the opener's balance under the
title), `economy_ld:shop/buy/<item id>` and `economy_ld:shop/sell/<item id>` (a
listing's BUY / SELL button, e.g. `economy_ld:shop/buy/minecraft:emerald`). The ids are stable — dialogs store
them. They light up only on a VectorLib 0.6.0+ runtime.

Building: `./gradlew build` (Java 21, Mojang mappings). The build expects
`libs/VectorLib-fabric-<version>.jar` to match `vectorlib_version` in `gradle.properties`, copied over from
the VectorLib project, and `libs/BusyLib-*.jar` — BusyLib is compile-only (plus dev runtime) for the
optional combat lock-out, and every BusyLib type is confined to `BusyCompat.Bridge`, which is loaded only
when the mod is actually installed.

## License

MIT — see [`LICENSE.txt`](LICENSE.txt). The jar bundles VectorLib (MIT) and the SQLite driver
(Apache-2.0), each under its own license.
