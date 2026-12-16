package com.gaigen.slatebank;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static com.gaigen.slatebank.BankLedger.Goal;
import static com.gaigen.slatebank.BankLedger.Kind;
import static com.gaigen.slatebank.BankLedger.Type;
import static com.gaigen.slatebank.BankLedger.require;
import static com.mojang.brigadier.arguments.BoolArgumentType.bool;
import static com.mojang.brigadier.arguments.BoolArgumentType.getBool;
import static com.mojang.brigadier.arguments.LongArgumentType.getLong;
import static com.mojang.brigadier.arguments.LongArgumentType.longArg;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

public final class BankMod {
    public static final String ID = "slate_bank";
    private static final UUID CONSOLE = new UUID(0, 0);

    private BankMod() {}

    public static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(ID, path); }

    static void join(ServerPlayer player) {
        var ledger = BankLedger.get(player.server);
        long now = System.currentTimeMillis();
        ledger.refillTreasury(now);
        ledger.refreshName(player.getUUID(), player.getGameProfile().getName());
        ledger.logIn(player.getUUID(), now);
    }

    static void tick(MinecraftServer server) {
        if (server.getTickCount() % 20 == 0) BankLedger.get(server).refillTreasury(System.currentTimeMillis());
    }

    static void receive(ServerPlayer player, BankPackets.Request packet) {
        if (!BankPlatform.canSend(player, BankPackets.View.TYPE)) return;
        var response = new JsonObject();
        try {
            var input = JsonParser.parseString(packet.json()).getAsJsonObject();
            var id = uuid(input, "call");
            response.addProperty("call", id.toString());
            response.add("data", execute(player, input, id, System.currentTimeMillis()));
        } catch (BankLedger.Rejected error) {
            response.addProperty("error", error.getMessage());
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException
                 | com.google.gson.JsonParseException error) {
            response.addProperty("error", "Invalid Bank request.");
        }
        BankPlatform.send(player, new BankPackets.View(response.toString()));
    }

    private static JsonObject execute(ServerPlayer player, JsonObject input, UUID operation, long now) {
        var ledger = BankLedger.get(player.server);
        ledger.refillTreasury(now);
        var actor = player.getUUID();
        var action = text(input, "op", 24);
        boolean admin = player.hasPermissions(2);
        var output = new JsonObject();
        switch (action) {
            case "view" -> {
                output = snapshot(player, ledger, now, admin);
                if (input.has("link")) {
                    var request = ledger.request(uuid(input, "link"));
                    if (request != null && request.involves(actor)) output.add("linkedRequest", requestJson(ledger, actor, request, now));
                }
                if (input.has("deliveryReceipt")) {
                    var entry = ledger.entry(uuid(input, "deliveryReceipt"));
                    if (entry != null && deliveryReceiptVisible(entry, actor)) {
                        output.add("linkedReceipt", entryJson(ledger, actor, entry));
                    }
                }
            }
            case "read" -> ledger.markRead(actor, Math.min(now, number(input, "through", Long.MAX_VALUE)));
            case "issue" -> {
                if (ledger.account(actor) == null) {
                    ledger.issue(actor, player.getGameProfile().getName());
                    ledger.logIn(actor, now);
                }
            }
            case "card" -> {
                var account = ledger.account(actor);
                require(account != null, "Open a Bank account first.");
                output.addProperty("number", account.card());
            }
            case "lookup" -> {
                var target = recipient(ledger, actor, card(input));
                output.addProperty("name", target.name());
                output.addProperty("online", player.server.getPlayerList().getPlayer(target.id()) != null);
            }
            case "transfer" -> {
                var target = recipient(ledger, actor, card(input));
                var entry = ledger.transfer(operation, actor, target.id(), amount(input), null, now);
                output.add("entry", entryJson(ledger, actor, entry));
            }
            case "request" -> {
                var target = ledger.byName(text(input, "name", 16));
                require(target != null, "No Bank account with that player name.");
                ledger.openRequest(operation, actor, target.id(), amount(input), text(input, "note", 55), now);
                output.addProperty("id", operation.toString());
            }
            case "share-request" -> {
                var request = ledger.request(uuid(input, "id"));
                require(request != null && request.from().equals(actor), "Request not found.");
                require(request.statusAt(now) == BankLedger.Status.OPEN, "This request is closed.");
                var sender = BankMessenger.number(player.server, actor);
                var contact = BankMessenger.number(player.server, request.to());
                require(sender > 0 && contact > 0, "Both players need a Messenger number to share this request.");
                output.addProperty("contact", contact);
            }
            case "decline", "cancel" -> ledger.closeRequest(uuid(input, "id"), actor, action.equals("cancel"), now);
            case "pay" -> {
                var request = ledger.request(uuid(input, "id"));
                require(request != null && request.to().equals(actor), "Request not found.");
                var entry = ledger.transfer(operation, actor, request.from(), request.amount(), request.id(), now);
                output.add("entry", entryJson(ledger, actor, entry));
            }
            case "claim" -> {
                if (!ledger.replay(operation, actor, Type.REWARD)) {
                    var rule = ledger.rule(text(input, "id", 40));
                    require(rule != null && rule.active(), "Reward is unavailable.");
                    require(!rule.automatic(), "This rule pays automatically when you mine.");
                    String limit = ledger.rewardLimit(actor, rule, now);
                    require(limit.isEmpty(), limit);
                    for (var goal : rule.objectives()) {
                        require(goalProgress(player, ledger, rule, goal, now) >= goal.units(), "Reward requirements have not been met.");
                    }
                    var itemGoal = rule.goal(Kind.ITEMS);
                    if (itemGoal != null) consume(player, item(itemGoal.source()), itemGoal.quantity());
                    ledger.reward(operation, actor, rule, now);
                }
                output.add("entry", entryJson(ledger, actor, ledger.entry(operation)));
            }
            case "fund" -> {
                require(admin, "Server operator permission is required.");
                var reason = text(input, "reason", 55);
                require(!reason.isBlank(), "Enter a funding reason.");
                ledger.fund(operation, actor, amount(input), reason, now);
            }
            case "auto-refill" -> {
                require(admin, "Server operator permission is required.");
                ledger.configureRefill(operation, actor, flag(input, "enabled"),
                        BankLedger.units(number(input, "target", BankLedger.MAX_OPERATION)), now);
            }
            case "grant-target" -> {
                require(admin, "Server operator permission is required.");
                var target = grantTarget(player.server, ledger, text(input, "name", 16));
                output.addProperty("id", target.id().toString());
                output.addProperty("name", target.name());
                output.addProperty("online", player.server.getPlayerList().getPlayer(target.id()) != null);
            }
            case "grant" -> {
                require(admin, "Server operator permission is required.");
                var target = ledger.knownRecipient(uuid(input, "recipient"));
                var payment = ledger.grant(operation, actor, target, amount(input), grantReason(text(input, "reason", 55)), now);
                output.addProperty("name", ledger.name(payment.recipient()));
                output.addProperty("amount", BankLedger.coins(payment.amount()));
                output.addProperty("reference", payment.id().toString());
            }
            case "pause" -> {
                require(admin, "Server operator permission is required.");
                ledger.setPaused(operation, actor, flag(input, "paused"), now);
            }
            case "rule" -> {
                require(admin, "Server operator permission is required.");
                ledger.saveRule(operation, actor, parseRule(player, input), now);
            }
            default -> throw new BankLedger.Rejected("Invalid Bank action.");
        }
        return output;
    }

    private static BankLedger.Rule parseRule(ServerPlayer player, JsonObject input) {
        var key = text(input, "id", 40);
        var title = text(input, "title", 36);
        require(key.matches("[a-z0-9][a-z0-9_-]{0,39}") && !title.isBlank(), "Enter a rule name and a valid rule ID.");
        Kind kind = Kind.valueOf(text(input, "kind", 16));
        boolean automatic = input.has("automatic") && flag(input, "automatic");
        require(!automatic || kind == Kind.MINING, "Automatic payout is available for Mining rules.");
        var objectives = new ArrayList<Goal>();
        String source = "";
        int quantity = 1;
        String secondary = null;
        int secondaryQuantity = 0;
        String dimension = null;
        if (kind == Kind.CONTRACT) {
            var raw = input.get("goals");
            require(raw != null && raw.isJsonArray(), "Choose the contract goals.");
            var goals = raw.getAsJsonArray();
            require(goals.size() >= 2 && goals.size() <= 5, "Choose between two and five contract goals.");
            var types = EnumSet.noneOf(Kind.class);
            for (var value : goals) {
                var data = value.getAsJsonObject();
                Kind type = Kind.valueOf(text(data, "kind", 16));
                require(type.counted() || type == Kind.LOGIN || type == Kind.ITEMS, "Choose a supported contract goal.");
                require(types.add(type), "Use each goal type once per contract.");
                objectives.add(parseGoal(player, data, type));
            }
        } else if (kind == Kind.EXPEDITION) {
            var mining = parseGoal(player, input, Kind.MINING);
            source = mining.source();
            quantity = mining.quantity();
            secondary = BankGameplay.mobTarget(text(input, "secondary", 100));
            secondaryQuantity = (int) number(input, "secondaryQuantity", 4096);
            require(secondaryQuantity > 0, "Enter a hunting goal greater than zero.");
            objectives.add(mining);
            objectives.add(new Goal(Kind.HUNTING, secondary, secondaryQuantity));
        } else {
            var goal = parseGoal(player, input, kind);
            objectives.add(goal);
            source = kind == Kind.EVENT ? key : goal.source();
            quantity = goal.quantity();
        }
        if (objectives.stream().anyMatch(goal -> goal.kind().counted())) {
            String world = text(input, "dimension", 100);
            if (!world.isEmpty()) {
                var location = ResourceLocation.tryParse(world);
                require(location != null && player.server.getLevel(ResourceKey.create(Registries.DIMENSION, location)) != null,
                        "Choose an available dimension.");
                dimension = location.toString();
            }
        }
        long payout = amount(input);
        long budget = BankLedger.units(number(input, "budget", BankLedger.MAX_OPERATION));
        boolean login = objectives.stream().anyMatch(goal -> goal.kind() == Kind.LOGIN);
        int limit = kind == Kind.ADVANCEMENT || login ? 1 : (int) number(input, "limit", automatic ? 1000 : 100);
        boolean daily = kind == Kind.CONTRACT && flag(input, "daily");
        require(budget >= payout && limit > 0, "Set a positive daily limit and a budget that covers one payout.");
        return new BankLedger.Rule(key, title, kind, source, automatic ? 1 : quantity, payout, limit, budget, flag(input, "active"),
                secondary, secondaryQuantity, dimension, kind == Kind.CONTRACT ? List.copyOf(objectives) : null, daily, automatic);
    }

    private static Goal parseGoal(ServerPlayer player, JsonObject input, Kind kind) {
        String target = "";
        int quantity = 1;
        switch (kind) {
            case ITEMS -> {
                Item item = item(text(input, "source", 100));
                require(item != null, "Choose a registered item.");
                target = BuiltInRegistries.ITEM.getKey(item).toString();
                quantity = goalQuantity(input, 576);
            }
            case ADVANCEMENT -> {
                var id = ResourceLocation.tryParse(text(input, "source", 100));
                require(id != null && player.server.getAdvancements().get(id) != null, "Advancement not found.");
                target = id.toString();
            }
            case MINING -> {
                target = BankGameplay.blockTarget(text(input, "source", 100));
                quantity = goalQuantity(input, 4096);
            }
            case HUNTING -> {
                target = BankGameplay.mobTarget(text(input, "source", 100));
                quantity = goalQuantity(input, 4096);
            }
            case PLAYTIME -> quantity = goalQuantity(input, 180);
            case FISHING -> quantity = goalQuantity(input, 4096);
            case EVENT, LOGIN -> {}
            default -> throw new BankLedger.Rejected("Invalid reward goal.");
        }
        return new Goal(kind, target, quantity);
    }

    private static int goalQuantity(JsonObject input, int max) {
        int quantity = (int) number(input, "quantity", max);
        require(quantity > 0, "Enter a goal greater than zero.");
        return quantity;
    }

    private static JsonObject snapshot(ServerPlayer player, BankLedger ledger, long now, boolean admin) {
        var actor = player.getUUID();
        var account = ledger.account(actor);
        var state = new JsonObject();
        state.addProperty("name", player.getGameProfile().getName());
        state.addProperty("admin", admin);
        state.addProperty("issued", account != null);
        state.addProperty("messenger", BankMessenger.available());
        state.addProperty("time", now);
        if (account != null) {
            state.addProperty("balance", BankLedger.coins(account.balance()));
            state.addProperty("last4", account.card().substring(8));
        }
        var requests = new JsonArray();
        int open = 0;
        var history = new JsonArray();
        var audit = new JsonArray();
        int unread = 0;
        for (var entry : ledger.entries()) {
            boolean personal = switch (entry.type()) {
                case GRANT, REWARD, MARKET_PAYOUT, MARKET_REFUND -> actor.equals(entry.recipient());
                case MARKET_HOLD -> actor.equals(entry.actor());
                case TRANSFER, PAYMENT, MARKET_SALE -> actor.equals(entry.actor()) || actor.equals(entry.recipient());
                default -> false;
            };
            if (history.size() < 30 && personal) {
                history.add(entryJson(ledger, actor, entry));
            }
            if (admin && audit.size() < 25) audit.add(auditJson(ledger, entry));
            if (actor.equals(entry.recipient()) && !actor.equals(entry.actor()) && entry.time() > ledger.readThrough(actor)) unread++;
        }
        for (var request : ledger.requests()) {
            if (!request.involves(actor)) continue;
            var status = request.statusAt(now);
            boolean incoming = actor.equals(request.to());
            if (incoming && status == BankLedger.Status.OPEN) open++;
            if (requests.size() >= 30 && status != BankLedger.Status.OPEN) continue;
            if (requests.size() >= 50) continue;
            requests.add(requestJson(ledger, actor, request, now));
        }
        state.addProperty("unread", unread);
        state.addProperty("open", open);
        state.add("requests", requests);
        state.add("history", history);
        var rules = new JsonArray();
        for (var rule : ledger.rules()) {
            if (!rule.active() && !admin) continue;
            var row = ruleJson(rule);
            var goals = new JsonArray();
            boolean complete = true;
            boolean started = false;
            for (var goal : rule.objectives()) {
                int progress = goalProgress(player, ledger, rule, goal, now);
                complete &= progress >= goal.units();
                started |= progress > 0;
                var objective = new JsonObject();
                objective.addProperty("kind", goal.kind().name());
                objective.addProperty("source", goal.source());
                objective.addProperty("quantity", goal.quantity());
                objective.addProperty("units", goal.units());
                objective.addProperty("progress", goal.kind() == Kind.ITEMS ? progress : Math.min(progress, goal.units()));
                switch (goal.kind()) {
                    case MINING -> objective.addProperty("target", BankGameplay.blockLabel(goal.source()));
                    case HUNTING -> objective.addProperty("target", BankGameplay.mobLabel(goal.source()));
                    case ITEMS -> objective.addProperty("target", itemName(goal.source()));
                    default -> {}
                }
                goals.add(objective);
            }
            row.add("goals", goals);
            var status = ledger.rewardLimit(actor, rule, now);
            boolean ready = status.isEmpty() && complete && !rule.automatic();
            if (status.isEmpty()) {
                if (rule.automatic()) status = "Pays on mining";
                else if (ready) status = "Ready";
                else if (rule.kind() == Kind.LOGIN) status = "Waiting for a server join.";
                else if (rule.kind() == Kind.ITEMS) status = "Needs items.";
                else status = started ? "In progress" : "Available";
            }
            row.addProperty("status", status);
            row.addProperty("ready", ready);
            if (rule.automatic()) row.addProperty("claimsToday", ledger.claimsToday(actor, rule.id(), now));
            if (admin) row.addProperty("paid", BankLedger.coins(ledger.paidToday(rule.id(), now)));
            rules.add(row);
        }
        state.add("rules", rules);
        if (admin) {
            state.add("audit", audit);
            state.addProperty("treasury", BankLedger.coins(ledger.treasury()));
            var refill = ledger.refillSettings(now);
            var schedule = new JsonObject();
            schedule.addProperty("enabled", refill.enabled());
            schedule.addProperty("target", BankLedger.coins(refill.target()));
            schedule.addProperty("nextCheck", refill.nextCheck());
            state.add("refill", schedule);
            state.addProperty("paused", ledger.paused());
            var dimensions = new JsonArray();
            player.server.levelKeys().stream().map(key -> key.location().toString()).sorted().forEach(dimensions::add);
            state.add("dimensions", dimensions);
        }
        return state;
    }

    private static JsonObject requestJson(BankLedger ledger, UUID actor, BankLedger.Request request, long now) {
        var incoming = actor.equals(request.to());
        var row = new JsonObject();
        row.addProperty("id", request.id().toString());
        row.addProperty("incoming", incoming);
        row.addProperty("peer", ledger.name(incoming ? request.from() : request.to()));
        row.addProperty("status", request.statusAt(now).name());
        row.addProperty("amount", BankLedger.coins(request.amount()));
        row.addProperty("note", request.note());
        row.addProperty("expires", request.expires());
        return row;
    }

    private static JsonObject ruleJson(BankLedger.Rule rule) {
        var row = new JsonObject();
        row.addProperty("id", rule.id());
        row.addProperty("title", rule.title());
        row.addProperty("kind", rule.kind().name());
        row.addProperty("source", rule.source());
        row.addProperty("quantity", rule.quantity());
        row.addProperty("payout", BankLedger.coins(rule.payout()));
        row.addProperty("limit", rule.playerLimit());
        row.addProperty("budget", BankLedger.coins(rule.budget()));
        row.addProperty("active", rule.active());
        row.addProperty("daily", rule.resetsDaily());
        row.addProperty("automatic", rule.automatic());
        row.addProperty("dimension", rule.dimension() == null ? "" : rule.dimension());
        if (rule.kind() == Kind.EXPEDITION) {
            row.addProperty("secondary", rule.secondary());
            row.addProperty("secondaryQuantity", rule.secondaryQuantity());
        }
        return row;
    }

    private static JsonObject entryJson(BankLedger ledger, UUID actor, BankLedger.Entry entry) {
        boolean incoming = actor.equals(entry.recipient());
        var row = baseEntry(entry);
        row.addProperty("amount", BankLedger.coins(incoming ? entry.amount() : -entry.amount()));
        row.addProperty("balance", BankLedger.coins(incoming ? entry.inBalance() : entry.outBalance()));
        if (!incoming && entry.type() == Type.MARKET_PAYOUT) row.addProperty("fromReserve", true);
        var peer = switch (entry.type()) {
            case REWARD -> entry.note();
            case MARKET_HOLD, MARKET_REFUND -> "Delivery";
            default -> ledger.name(incoming ? entry.actor() : entry.recipient());
        };
        row.addProperty("peer", peer);
        if (entry.type() == Type.GRANT || entry.type() == Type.MARKET_HOLD || entry.type() == Type.MARKET_PAYOUT ||
                entry.type() == Type.MARKET_REFUND || entry.type() == Type.MARKET_SALE) row.addProperty("note", entry.note());
        if (entry.request() != null) row.addProperty("request", entry.request().toString());
        return row;
    }

    private static boolean deliveryReceiptVisible(BankLedger.Entry entry, UUID actor) {
        return switch (entry.type()) {
            case MARKET_SALE, MARKET_PAYOUT -> actor.equals(entry.actor()) || actor.equals(entry.recipient());
            case MARKET_REFUND -> actor.equals(entry.recipient());
            default -> false;
        };
    }

    private static JsonObject auditJson(BankLedger ledger, BankLedger.Entry entry) {
        var row = baseEntry(entry);
        row.addProperty("actor", ledger.name(entry.actor()));
        row.addProperty("recipient", ledger.name(entry.recipient()));
        row.addProperty("amount", BankLedger.coins(entry.amount()));
        if (entry.type() != Type.PAYMENT) row.addProperty("note", entry.note());
        return row;
    }

    private static JsonObject baseEntry(BankLedger.Entry entry) {
        var row = new JsonObject();
        row.addProperty("id", entry.id().toString());
        row.addProperty("type", entry.type().name());
        row.addProperty("time", entry.time());
        return row;
    }

    private static int goalProgress(ServerPlayer player, BankLedger ledger, BankLedger.Rule rule, Goal goal, long now) {
        var id = player.getUUID();
        return switch (goal.kind()) {
            case ITEMS -> count(player, item(goal.source()));
            case EVENT -> ledger.eventReady(id, rule.id()) ? 1 : 0;
            case LOGIN -> ledger.loggedInToday(id, now) ? 1 : 0;
            case MINING, HUNTING, PLAYTIME, FISHING -> ledger.progress(id, rule, goal.kind(), now);
            case ADVANCEMENT -> {
                var key = ResourceLocation.tryParse(goal.source());
                var advancement = key == null ? null : player.server.getAdvancements().get(key);
                yield advancement != null && player.getAdvancements().getOrStartProgress(advancement).isDone() ? 1 : 0;
            }
            default -> 0;
        };
    }

    private static String itemName(String key) {
        Item item = item(key);
        return item == null ? key : new ItemStack(item).getHoverName().getString();
    }

    private static Item item(String key) {
        var id = ResourceLocation.tryParse(key);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id) || id.equals(ResourceLocation.withDefaultNamespace("air"))) return null;
        return BuiltInRegistries.ITEM.get(id);
    }

    private static int count(ServerPlayer player, Item expected) {
        if (expected == null) return 0;
        int total = 0;
        for (var stack : player.getInventory().items) if (matches(stack, expected)) total += stack.getCount();
        return total;
    }

    private static boolean matches(ItemStack stack, Item item) {
        return stack.is(item) && stack.getComponentsPatch().isEmpty();
    }

    private static void consume(ServerPlayer player, Item item, int amount) {
        var inventory = player.getInventory();
        for (var stack : inventory.items) {
            if (amount == 0) break;
            if (!matches(stack, item)) continue;
            int taken = Math.min(amount, stack.getCount());
            stack.shrink(taken);
            amount -= taken;
        }
        inventory.setChanged();
        player.containerMenu.broadcastChanges();
    }

    private static BankLedger.Account recipient(BankLedger ledger, UUID actor, String card) {
        require(ledger.account(actor) != null, "Open a Bank account first.");
        var target = ledger.byCard(card);
        require(target != null, "Card not found on this server.");
        require(!target.id().equals(actor), "This is your own card.");
        return target;
    }

    private static String card(JsonObject request) {
        String card = text(request, "card", 20).replace(" ", "").replace("-", "");
        require(card.matches("[0-9]{12}"), "Enter all 12 digits of the card number.");
        return card;
    }

    private static String text(JsonObject input, String key, int max) {
        var field = input.get(key);
        require(field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isString(), "Invalid Bank request.");
        var value = field.getAsString().strip();
        require(value.length() <= max && value.chars().noneMatch(Character::isISOControl), "Invalid Bank field.");
        return value;
    }

    private static boolean flag(JsonObject input, String key) {
        var value = input.get(key);
        require(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(), "Invalid Bank setting.");
        return value.getAsBoolean();
    }

    private static UUID uuid(JsonObject input, String key) {
        return UUID.fromString(text(input, key, 36));
    }

    private static long number(JsonObject input, String key, long max) {
        var field = input.get(key);
        require(field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isNumber()
                && field.getAsString().matches("[0-9]{1,19}"), "Enter a whole number.");
        long result = Long.parseLong(field.getAsString());
        require(result <= max, "Amount or limit is too high.");
        return result;
    }

    private static long amount(JsonObject input) {
        var amount = input.get("amount");
        require(amount != null && amount.isJsonPrimitive() && amount.getAsJsonPrimitive().isNumber()
                && amount.getAsString().matches("[0-9]{1,7}(?:\\.[0-9]{1,2})?"), "Enter an amount with at most two decimal places.");
        long units = new BigDecimal(amount.getAsString()).movePointRight(2).longValueExact();
        BankLedger.requireAmount(units);
        return units;
    }

    private static UUID actor(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer player ? player.getUUID() : CONSOLE;
    }

    private static BankLedger.Recipient grantTarget(MinecraftServer server, BankLedger ledger, String name) {
        require(name.matches("[A-Za-z0-9_]{1,16}"), "Enter a Minecraft player name.");
        var online = server.getPlayerList().getPlayerByName(name);
        if (online == null) return ledger.knownRecipient(name);
        ledger.refreshName(online.getUUID(), online.getGameProfile().getName());
        return new BankLedger.Recipient(online.getUUID(), online.getGameProfile().getName());
    }

    private static String grantReason(String reason) {
        reason = reason.strip();
        require(!reason.isBlank() && reason.length() <= 55 && reason.chars().noneMatch(Character::isISOControl),
                "Enter a reward reason of 1–55 characters.");
        return reason;
    }

    static void commands(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("slatebank").requires(source -> source.hasPermission(2))
                .then(Commands.literal("fund").then(Commands.argument("amount", longArg(1, BankLedger.MAX_OPERATION))
                        .then(Commands.argument("reason", greedyString()).executes(context -> report(context.getSource(), () -> {
                            var source = context.getSource();
                            var reason = getString(context, "reason");
                            require(!reason.isBlank() && reason.length() <= 55, "Use a funding reason of 1–55 characters.");
                            BankLedger.get(source.getServer()).fund(UUID.randomUUID(), actor(source), BankLedger.units(getLong(context, "amount")),
                                    reason, System.currentTimeMillis());
                            return "Treasury funded.";
                        })))))
                .then(Commands.literal("refill")
                        .then(Commands.literal("off").executes(context -> report(context.getSource(),
                                () -> changeRefill(context.getSource(), false, 0))))
                        .then(Commands.argument("target", longArg(1, BankLedger.MAX_OPERATION)).executes(context ->
                                report(context.getSource(), () -> changeRefill(context.getSource(), true, BankLedger.units(getLong(context, "target")))))))
                .then(Commands.literal("grant").then(Commands.argument("player", word())
                        .then(Commands.argument("amount", longArg(1, BankLedger.MAX_OPERATION))
                                .then(Commands.argument("reason", greedyString()).executes(context -> report(context.getSource(), () -> {
                                    var source = context.getSource();
                                    var ledger = BankLedger.get(source.getServer());
                                    var target = grantTarget(source.getServer(), ledger, getString(context, "player"));
                                    var payment = ledger.grant(UUID.randomUUID(), actor(source), target, BankLedger.units(getLong(context, "amount")),
                                            grantReason(getString(context, "reason")), System.currentTimeMillis());
                                    return "Granted " + BankLedger.coins(payment.amount()).toPlainString() + " coins to " + target.name() + ".";
                                }))))))
                .then(Commands.literal("pause").then(Commands.argument("paused", bool()).executes(context -> report(context.getSource(), () -> {
                    var source = context.getSource();
                    boolean paused = getBool(context, "paused");
                    BankLedger.get(source.getServer()).setPaused(UUID.randomUUID(), actor(source), paused, System.currentTimeMillis());
                    return paused ? "Reward payouts paused." : "Reward payouts resumed.";
                }))))
                .then(Commands.literal("event").then(Commands.argument("player", EntityArgument.player())
                        .then(Commands.argument("rule", word()).then(Commands.argument("completion", word()).executes(context ->
                                report(context.getSource(), () -> {
                                    var completion = getString(context, "completion");
                                    require(completion.length() <= 96, "Use a completion ID of at most 96 characters.");
                                    var player = EntityArgument.getPlayer(context, "player");
                                    boolean added = BankLedger.get(player.server).registerEvent(player.getUUID(), getString(context, "rule"), completion);
                                    return added ? "Reward event recorded." : "Completion already recorded.";
                                })))))));
    }

    private static String changeRefill(CommandSourceStack source, boolean enabled, long target) {
        var ledger = BankLedger.get(source.getServer());
        long now = System.currentTimeMillis();
        if (!enabled) target = ledger.refillSettings(now).target();
        ledger.configureRefill(UUID.randomUUID(), actor(source), enabled, target, now);
        return enabled ? "Daily treasury target set to " + BankLedger.coins(target).toPlainString() + " coins." : "Daily treasury refill disabled.";
    }

    @FunctionalInterface
    private interface Command { String run() throws com.mojang.brigadier.exceptions.CommandSyntaxException; }

    private static int report(CommandSourceStack source, Command command) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        try {
            String message = command.run();
            source.sendSuccess(() -> Component.literal(message), true);
            return 1;
        } catch (BankLedger.Rejected error) {
            source.sendFailure(Component.literal(error.getMessage()));
            return 0;
        }
    }
}
