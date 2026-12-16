# Pocket Slate Bank

Bank adds world-local coins to Pocket Slate on Minecraft 1.21.1. Install the matching Fabric or NeoForge build on the server and on each client. Both sides need Java 21 and Pocket Slate 0.1.0-chromium.35 or later. Clients also need Inlay Web 0.1.0-probe.24 or later with Chromium configured.

## Player accounts

Open **Bank → Get a card**. Each Minecraft UUID has one account per server world, starting at zero coins. Open **My card** to reveal and copy the twelve-digit number. For a transfer, paste the recipient's card number, review the name and amount, then confirm. The recipient can be offline.

Use **Requests → New request** to ask another player with a Bank account for a specific amount. The recipient can review and pay or decline it. The sender can cancel an open request. Requests expire after 48 hours. A paid request appears in both players' activity with the same receipt reference.

With **Pocket Slate Messenger 0.1.1+** installed on both sides, open your outgoing request and choose **Send in Messages**. The recipient can open the request from the conversation, including after reconnecting, and review it in Bank. Only the two participants can open that request. The message shares a request link and keeps both card numbers private.

With a compatible **Pocket Slate Delivery** build installed, players can use Bank coins for sales, buying listings and courier rewards. Buying listings and courier jobs reserve their coin payment at publication. The recipient is credited when the item or parcel is turned in. Cancelling an eligible listing refunds the author. Reservations, payments and refunds are shown in Bank's Activity. Purchased items and delivered cargo are collected in Delivery's **Pickups**.

Open a new transaction in **Delivery → History → Activity** to view the corresponding receipt in Bank. For a partially filled listing, the receipt shows the payment for that batch. The listing author can also open the receipt for any unused coins refunded on cancellation.

Balances, transfers and payment requests support hundredths of a coin. Existing whole-coin balances keep their value when the world opens in this build. Delivery can pay a fractional amount for each item in a buying listing.

## Server rewards

Operators with permission level 2 can open **Bank → Server bank**. Fund the treasury, add and enable a rule, and view the audit log. A new world starts with an empty treasury and no rules. Pausing rewards leaves player transfers and payments available.

Each reward rule has its own payout amount, daily cap per player, and daily budget for that rule across all players. The treasury is shared by the rules. Daily limits reset at midnight UTC.

**Server bank → Daily auto-refill** optionally tops up the treasury to a target, up to 1,000,000 coins. The server checks once per UTC day, at midnight if it is running or when it next starts. The first enabled check can run on the day you configure it. If the balance is already at or above the target, the check leaves that balance in place. Changing the target after a check applies to the next UTC day. Actual top-ups are listed in the audit log.

Use **Server bank → Grant reward** to pay a player by Minecraft username. The review shows the resolved player before payment. The reward goes out of the treasury, works when the recipient is offline, and appears in their Activity with the reason. A player the bank previously saw join can receive a grant before opening an account. Their account is created on the first successful grant.

- **Item turn-in** uses the game's item registry. Search by item name or mod. Turning in items uses ordinary, unmodified stacks from the main inventory.
- **Mining** tracks blocks mined by the player. Select a block or a block tag such as `#minecraft:iron_ores`, then set the quantity. Each position counts at most once per rule per UTC day. Blocks placed by players at other positions can still count.
- **Mining → Pay per block** credits coins immediately for each eligible block. For example, choose `minecraft:dirt` and set 1 coin per block. The treasury and both daily limits still apply. The bank tracks ordinary placements matching a configured automatic rule and follows those marks when pistons move the blocks. Recorded placements are excluded. This tracking does not classify blocks already in the world before the rule was configured.
- **Hunting** tracks kills credited to the player. Select a mob or an entity tag such as `#minecraft:skeletons` and set the kill goal.
- **Expedition** requires both a mining goal and a hunting goal. For example, mine 8 blocks in the Iron Ores tag and hunt 3 skeletons in the Overworld.
- **Daily check-in** pays once per player per UTC day after an actual server join. Opening Bank or reconnecting again that day does not refresh the payout. Opening a first account during the session qualifies for that day.
- **Active play** measures time in Survival or Adventure while the player has acted within the past 45 seconds. Set a target in minutes. Time on the server while AFK beyond that grace period does not count.
- **Fishing** counts fish credited to the player's Minecraft fishing statistic.
- **Custom contract** combines two to five goals from item turn-in, mining, hunting, daily check-in, active play and fishing. All goals must be met before claiming. Items are taken only when the payout goes through. A contract can reset its progress at midnight UTC. Contracts with a daily check-in always reset daily and pay at most once per player per day.
- **Advancement** pays once per player. Use the advancement ID, such as `minecraft:story/mine_stone`. The server verifies that the player earned it.
- **Server event** pays for a completion recorded by a trusted server command or function. Use a unique completion ID for each completion. Reusing the same ID for the same player and rule does not create another reward.

Mining, Hunting, Expedition, Active play, Fishing and the tracked activities in a Custom contract can be limited to a dimension. Tracked progress starts after the rule is enabled and the player has an account. Creative and spectator activity is excluded from gameplay progress. Progress survives a normal server restart and stores up to one completed goal at a time. Claiming the payout spends the required progress.

```text
/slatebank fund 500 Workshop contract budget
/slatebank refill 500
/slatebank refill off
/slatebank grant PlayerName 25 Helped build the town hall
/slatebank pause true
/slatebank pause false
/slatebank event PlayerName harbor-shift dock_quest_0042
```

In the last example, `harbor-shift` is the ID of an existing Server event rule. Account data, payments, receipts, rules and the treasury persist in `<world>/data/slate_bank.dat`.

## Build

Use JDK 21. Point Gradle at the official Pocket Slate and Inlay Web JARs for the loader being built.

```powershell
.\gradlew.bat "-PphoneJar=C:/mods/pocket-slate-0.1.0-chromium.35+1.21.1-fabric.jar" "-PinlayJar=C:/mods/inlay-web-0.1.0-probe.24+1.21.1-fabric.jar" build
.\gradlew.bat -p ports/neoforge "-PphoneJar=C:/mods/pocket-slate-0.1.0-chromium.35+1.21.1-neoforge.jar" "-PinlayJar=C:/mods/inlay-web-0.1.0-probe.24+1.21.1-neoforge.jar" build
```

The mod JARs are written to `build/libs/` for Fabric and `ports/neoforge/build/libs/` for NeoForge.
