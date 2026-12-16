package com.gaigen.slatebank;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

final class BankLedger extends SavedData {
    static final long MAX_OPERATION = 1_000_000;
    static final int UNITS_PER_COIN = 100;
    static final long MAX_OPERATION_UNITS = MAX_OPERATION * UNITS_PER_COIN;
    static final long MAX_BALANCE = 9_000_000_000_000L * UNITS_PER_COIN;
    static final long REQUEST_LIFETIME = 48 * 60 * 60 * 1000L;
    private static final long UTC_DAY_MILLIS = 86_400_000L;
    private static final Gson JSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Factory<BankLedger> FACTORY = new Factory<>(BankLedger::new, BankLedger::load, null);

    record Account(UUID id, String name, String card, long balance) {
        Account withBalance(long next) { return new Account(id, name, card, next); }
    }

    record Recipient(UUID id, String name) {}

    enum Kind {
        ITEMS, ADVANCEMENT, EVENT, MINING, HUNTING, EXPEDITION, LOGIN, PLAYTIME, FISHING, CONTRACT;

        boolean counted() { return this == MINING || this == HUNTING || this == PLAYTIME || this == FISHING; }
    }

    record Goal(Kind kind, String source, int quantity) {
        int units() { return kind == Kind.PLAYTIME ? quantity * 60 : quantity; }
    }

    record Rule(String id, String title, Kind kind, String source, int quantity, long payout,
                int playerLimit, long budget, boolean active, String secondary, int secondaryQuantity, String dimension,
                List<Goal> goals, boolean daily, boolean automatic) {
        List<Goal> objectives() {
            if (kind == Kind.CONTRACT) return goals;
            if (kind == Kind.EXPEDITION) {
                return List.of(new Goal(Kind.MINING, source, quantity), new Goal(Kind.HUNTING, secondary, secondaryQuantity));
            }
            return List.of(new Goal(kind, source, Math.max(1, quantity)));
        }

        Goal goal(Kind type) {
            for (var goal : objectives()) if (goal.kind == type) return goal;
            return null;
        }

        boolean resetsDaily() { return daily || goal(Kind.LOGIN) != null; }
        boolean inDimension(String world) { return dimension == null || dimension.isEmpty() || dimension.equals(world); }
    }

    private record Progress(int mined, int hunted) {}
    private record Counters(long day, Map<Kind, Integer> values) {}
    private record MinedDay(long start, Set<String> positions) {}

    enum Status { OPEN, PAID, DECLINED, CANCELLED, EXPIRED }

    record Request(UUID id, UUID from, UUID to, long amount, String note, long expires, Status status) {
        Status statusAt(long now) { return status == Status.OPEN && now >= expires ? Status.EXPIRED : status; }
        Request close(Status next) { return new Request(id, from, to, amount, note, expires, next); }
        boolean involves(UUID player) { return from.equals(player) || to.equals(player); }
    }

    enum Type { TRANSFER, PAYMENT, MARKET_SALE, MARKET_HOLD, MARKET_PAYOUT, MARKET_REFUND, REWARD, GRANT, FUND, REFILL, REFILL_SETTINGS, RULE, PAUSE }

    record RefillSettings(boolean enabled, long target, long nextCheck) {}

    record Entry(UUID id, Type type, UUID actor, UUID recipient, long amount, long outBalance,
                 long inBalance, String note, String rule, long time, UUID request) {}

    private record DeliveryHold(UUID owner, long amount, String note) {}
    private record DeliveryResolution(UUID recipient, boolean refunded, UUID receipt) {}
    private record DeliveryPart(UUID listing, @SerializedName("recipient") UUID participant, long amount, UUID receipt) {}

    private static final class State {
        Map<UUID, Account> accounts = new LinkedHashMap<>();
        Map<UUID, String> knownNames = new LinkedHashMap<>();
        LinkedHashMap<UUID, Request> requests = new LinkedHashMap<>();
        Map<UUID, UUID> deliverySales = new HashMap<>();
        Map<UUID, UUID> deliverySaleReceipts = new HashMap<>();
        Map<UUID, DeliveryHold> deliveryHolds = new HashMap<>();
        Map<UUID, DeliveryResolution> deliveryResolutions = new HashMap<>();
        Map<UUID, DeliveryPart> deliveryParts = new HashMap<>();
        Map<String, Rule> rules = new LinkedHashMap<>();
        LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>();
        Map<UUID, Map<String, ArrayList<String>>> events = new LinkedHashMap<>();
        Map<UUID, Long> readThrough = new LinkedHashMap<>();
        Map<UUID, Map<String, Progress>> progress = new LinkedHashMap<>();
        Map<UUID, Map<String, Counters>> counters = new LinkedHashMap<>();
        Map<UUID, Long> loginDay = new LinkedHashMap<>();
        Map<String, MinedDay> minedToday = new LinkedHashMap<>();
        Map<String, Map<Long, String>> placedBlocks = new LinkedHashMap<>();
        long treasury;
        boolean paused;
        boolean refillEnabled;
        long refillTarget;
        long refillDay = Long.MIN_VALUE;
        int monetaryScale;
    }

    private final State state;
    private long indexedDay = Long.MIN_VALUE;
    private final Map<String, DailyPayouts> payouts = new HashMap<>();

    private static final class DailyPayouts {
        long spent;
        final Map<UUID, Integer> counts = new HashMap<>();
    }

    BankLedger() {
        this(new State());
        state.monetaryScale = UNITS_PER_COIN;
    }
    private BankLedger(State state) { this.state = state; }

    static BankLedger get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, BankMod.ID);
    }

    private static BankLedger load(CompoundTag tag, HolderLookup.Provider registries) {
        String json = tag.contains("ledger_json") ? new String(tag.getByteArray("ledger_json"), StandardCharsets.UTF_8)
                : tag.getString("ledger");
        var ledger = new BankLedger(JSON.fromJson(json, State.class));
        if (ledger.state.monetaryScale == 0) ledger.convertWholeCoins();
        return ledger;
    }

    private void convertWholeCoins() {
        state.accounts.replaceAll((id, account) -> account.withBalance(units(account.balance)));
        state.requests.replaceAll((id, request) -> new Request(id, request.from, request.to, units(request.amount),
                request.note, request.expires, request.status));
        state.rules.replaceAll((id, rule) -> new Rule(id, rule.title, rule.kind, rule.source, rule.quantity,
                units(rule.payout), rule.playerLimit, units(rule.budget), rule.active, rule.secondary, rule.secondaryQuantity,
                rule.dimension, rule.goals, rule.daily, rule.automatic));
        state.entries.replaceAll((id, entry) -> new Entry(id, entry.type, entry.actor, entry.recipient, units(entry.amount),
                units(entry.outBalance), units(entry.inBalance), entry.note, entry.rule, entry.time, entry.request));
        state.deliveryHolds.replaceAll((id, hold) -> new DeliveryHold(hold.owner, units(hold.amount), hold.note));
        state.treasury = units(state.treasury);
        state.refillTarget = units(state.refillTarget);
        state.monetaryScale = UNITS_PER_COIN;
        setDirty();
    }

    static long units(long whole) { return Math.multiplyExact(whole, UNITS_PER_COIN); }
    static BigDecimal coins(long units) { return BigDecimal.valueOf(units, 2).stripTrailingZeros(); }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        // Entries and both sides of each transfer share the same world data file.
        tag.putByteArray("ledger_json", JSON.toJson(state).getBytes(StandardCharsets.UTF_8));
        return tag;
    }

    Account account(UUID id) { return state.accounts.get(id); }
    Request request(UUID id) { return state.requests.get(id); }
    Rule rule(String id) { return state.rules.get(id); }
    Entry entry(UUID id) { return state.entries.get(id); }
    Iterable<Request> requests() { return state.requests.sequencedValues().reversed(); }
    Iterable<Entry> entries() { return state.entries.sequencedValues().reversed(); }
    Iterable<Rule> rules() { return state.rules.values(); }
    long treasury() { return state.treasury; }
    boolean paused() { return state.paused; }
    RefillSettings refillSettings(long now) {
        return new RefillSettings(state.refillEnabled, state.refillTarget,
                Math.max(dayStart(now), state.refillDay) + UTC_DAY_MILLIS);
    }

    long readThrough(UUID actor) { return state.readThrough.getOrDefault(actor, 0L); }

    void markRead(UUID actor, long through) {
        state.readThrough.put(actor, Math.max(readThrough(actor), through));
        setDirty();
    }

    Account byCard(String card) {
        return state.accounts.values().stream().filter(account -> account.card.equals(card)).findFirst().orElse(null);
    }

    Account byName(String name) {
        return state.accounts.values().stream().filter(account -> account.name.equalsIgnoreCase(name))
                .reduce((first, second) -> second).orElse(null);
    }

    Recipient knownRecipient(String name) {
        UUID match = null;
        for (var entry : state.knownNames.entrySet()) {
            if (!entry.getValue().equalsIgnoreCase(name)) continue;
            require(match == null, "Several players have used this name. Ask the recipient to come online.");
            match = entry.getKey();
        }
        for (var account : state.accounts.values()) {
            if (state.knownNames.containsKey(account.id) || !account.name.equalsIgnoreCase(name)) continue;
            require(match == null, "Several players have used this name. Ask the recipient to come online.");
            match = account.id;
        }
        require(match != null, "No player with that name has joined this server.");
        return new Recipient(match, name(match));
    }

    Recipient knownRecipient(UUID id) {
        String name = state.knownNames.get(id);
        Account account = account(id);
        require(name != null || account != null, "The selected player was not found on this server.");
        return new Recipient(id, name != null ? name : account.name);
    }

    Account issue(UUID id, String name) {
        Account existing = account(id);
        if (existing != null) return existing;
        String card;
        do {
            card = "7318" + String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
        } while (byCard(card) != null);
        var issued = new Account(id, name, card, 0);
        state.accounts.put(id, issued);
        setDirty();
        return issued;
    }

    void refreshName(UUID id, String name) {
        if (!Objects.equals(state.knownNames.put(id, name), name)) setDirty();
        Account account = account(id);
        if (account == null || account.name.equals(name)) return;
        state.accounts.put(id, new Account(id, name, account.card, account.balance));
        setDirty();
    }

    void logIn(UUID player, long now) {
        if (loggedInToday(player, now)) return;
        state.loginDay.put(player, dayStart(now));
        setDirty();
    }

    boolean loggedInToday(UUID player, long now) {
        return state.loginDay.getOrDefault(player, Long.MIN_VALUE) == dayStart(now);
    }

    String name(UUID id) {
        Account account = id == null ? null : account(id);
        return account == null ? state.knownNames.getOrDefault(id, "Server") : account.name;
    }

    void openRequest(UUID id, UUID actor, UUID recipient, long amount, String note, long now) {
        require(account(actor) != null && account(recipient) != null && !actor.equals(recipient), "Choose another player with a Bank account.");
        requireAmount(amount);
        Request existing = request(id);
        if (existing != null) {
            require(existing.from.equals(actor) && existing.to.equals(recipient) && existing.amount == amount
                    && existing.note.equals(note), "Request ID is already in use.");
            return;
        }
        int open = 0;
        for (Request request : requests()) {
            if (request.statusAt(now) != Status.OPEN) continue;
            if (request.from.equals(actor)) open++;
            require(open < 12, "You already have 12 open requests.");
        }
        state.requests.put(id, new Request(id, actor, recipient, amount, note, now + REQUEST_LIFETIME, Status.OPEN));
        setDirty();
    }

    void closeRequest(UUID id, UUID actor, boolean cancel, long now) {
        Request request = request(id);
        require(request != null && actor.equals(cancel ? request.from : request.to), "Request not found.");
        Status result = cancel ? Status.CANCELLED : Status.DECLINED;
        if (request.status == result) return;
        require(request.statusAt(now) == Status.OPEN, "This request is closed.");
        state.requests.put(id, request.close(result));
        setDirty();
    }

    boolean replay(UUID id, UUID actor, Type type) {
        Entry entry = entry(id);
        if (entry == null) return false;
        require(actor.equals(entry.actor) && entry.type == type, "Operation ID is already in use.");
        return true;
    }

    Entry transfer(UUID id, UUID player, UUID recipient, long amount, UUID requestId, long now) {
        Type type = requestId == null ? Type.TRANSFER : Type.PAYMENT;
        if (replay(id, player, type)) return entry(id);
        requireAmount(amount);
        Account from = account(player);
        Account to = account(recipient);
        require(from != null && to != null && !player.equals(recipient), "Choose another player with a Bank account.");
        Request request = requestId == null ? null : request(requestId);
        if (requestId != null) {
            require(request != null && request.to.equals(player) && request.from.equals(recipient)
                    && request.amount == amount && request.statusAt(now) == Status.OPEN, "This request is closed.");
        }
        var entry = moveCoins(id, type, from, to, amount, request == null ? "" : request.note, now, requestId);
        if (request != null) state.requests.put(request.id, request.close(Status.PAID));
        return entry;
    }

    UUID deliveryBuyer(UUID listing) { return state.deliverySales.get(listing); }

    String deliveryState(UUID listing) {
        if (state.deliveryHolds.containsKey(listing)) return "held";
        var resolution = state.deliveryResolutions.get(listing);
        if (resolution != null) return resolution.refunded ? "refunded" : "paid";
        return deliveryBuyer(listing) == null ? "none" : "sold";
    }

    UUID deliveryRecipient(UUID listing) {
        var resolution = state.deliveryResolutions.get(listing);
        return resolution == null ? null : resolution.recipient;
    }

    UUID deliveryReceipt(UUID event) {
        var part = state.deliveryParts.get(event);
        if (part != null) return part.receipt;
        var resolution = state.deliveryResolutions.get(event);
        return resolution != null ? resolution.receipt : state.deliverySaleReceipts.get(event);
    }

    boolean canReceive(UUID player, long amount) {
        var account = account(player);
        return account != null && amount > 0 && incomingRoom(account) >= amount;
    }

    String reserveDelivery(MinecraftServer server, UUID listing, UUID payer, long amount, String note, long now) {
        var stateName = deliveryState(listing);
        if (stateName.equals("held")) {
            var hold = state.deliveryHolds.get(listing);
            return hold.owner.equals(payer) && hold.amount == amount ? "" : "taken";
        }
        if (!stateName.equals("none")) return "taken";
        var account = account(payer);
        if (account == null) return "bank_account";
        if (amount < 1 || amount > MAX_OPERATION_UNITS) return "invalid";
        if (account.balance < amount) return "bank_funds";
        var entry = new Entry(UUID.randomUUID(), Type.MARKET_HOLD, payer, null, amount, account.balance - amount, 0, note, "", now, null);
        return saveEscrowChange(server, listing, null, new DeliveryHold(payer, amount, note), null, account, entry.outBalance, entry, null);
    }

    String finishDelivery(MinecraftServer server, UUID listing, UUID recipient, long now) {
        var hold = state.deliveryHolds.get(listing);
        boolean refund = recipient == null;
        if (hold == null) {
            var resolution = state.deliveryResolutions.get(listing);
            return resolution != null && resolution.refunded == refund &&
                    (refund || resolution.recipient.equals(recipient)) ? "" : "taken";
        }
        var payee = account(refund ? hold.owner : recipient);
        if (payee == null) return "bank_account";
        if (!refund && (hold.owner.equals(recipient) || incomingRoom(payee) < hold.amount)) return "bank_limit";
        var entry = new Entry(UUID.randomUUID(), refund ? Type.MARKET_REFUND : Type.MARKET_PAYOUT,
                refund ? null : hold.owner, payee.id, hold.amount, refund ? 0 : account(hold.owner).balance,
                payee.balance + hold.amount, hold.note, "", now, null);
        return saveEscrowChange(server, listing, hold, null, new DeliveryResolution(payee.id, refund, entry.id), payee, entry.inBalance, entry, null);
    }

    boolean deliveryPartPaid(UUID listing, UUID operation, UUID participant, long amount) {
        var part = state.deliveryParts.get(operation);
        return part != null && part.listing.equals(listing) && part.participant.equals(participant) && part.amount == amount;
    }

    boolean deliveryPartSeen(UUID operation) { return state.deliveryParts.containsKey(operation); }

    String payDeliveryPart(MinecraftServer server, UUID listing, UUID operation, UUID recipient, long amount, long now) {
        if (state.deliveryParts.containsKey(operation)) return deliveryPartPaid(listing, operation, recipient, amount) ? "" : "taken";
        var hold = state.deliveryHolds.get(listing);
        if (hold == null || amount < 1 || amount > hold.amount || recipient.equals(hold.owner)) return "taken";
        var account = account(recipient);
        if (account == null) return "bank_account";
        if (incomingRoom(account) < amount) return "bank_limit";
        var remaining = hold.amount - amount;
        var next = remaining > 0 ? new DeliveryHold(hold.owner, remaining, hold.note) : null;
        var entry = new Entry(UUID.randomUUID(), Type.MARKET_PAYOUT, hold.owner, recipient, amount, account(hold.owner).balance,
                account.balance + amount, hold.note, "", now, null);
        var resolution = remaining == 0 ? new DeliveryResolution(recipient, false, entry.id) : null;
        return saveEscrowChange(server, listing, hold, next, resolution, account, entry.inBalance, entry, operation);
    }

    private String saveEscrowChange(MinecraftServer server, UUID listing, DeliveryHold previous, DeliveryHold next,
                                    DeliveryResolution resolution, Account account, long balance, Entry entry, UUID part) {
        boolean wasDirty = isDirty();
        if (next != null) state.deliveryHolds.put(listing, next);
        else state.deliveryHolds.remove(listing);
        if (resolution != null) state.deliveryResolutions.put(listing, resolution);
        if (part != null) state.deliveryParts.put(part, new DeliveryPart(listing, entry.recipient, entry.amount, entry.id));
        state.accounts.put(account.id, account.withBalance(balance));
        record(entry);
        try {
            persistMarketplace(server);
            return "";
        } catch (IOException | RuntimeException failure) {
            if (previous != null) state.deliveryHolds.put(listing, previous);
            else state.deliveryHolds.remove(listing);
            state.deliveryResolutions.remove(listing);
            if (part != null) state.deliveryParts.remove(part);
            state.accounts.put(account.id, account);
            state.entries.remove(entry.id);
            setDirty(wasDirty);
            LoggerFactory.getLogger(BankMod.ID).warn("Could not save marketplace reservation {}", listing, failure);
            return "bank_unavailable";
        }
    }

    String settleDelivery(MinecraftServer server, UUID listing, UUID buyer, UUID seller, long amount, String note, long now) {
        return settleDelivery(server, listing, null, buyer, seller, amount, note, now);
    }

    String settleDelivery(MinecraftServer server, UUID listing, UUID operation, UUID buyer, UUID seller, long amount, String note, long now) {
        if (operation != null && deliveryPartSeen(operation)) return deliveryPartPaid(listing, operation, buyer, amount) ? "" : "taken";
        if (!deliveryState(listing).equals("none")) return "taken";
        var from = account(buyer);
        var to = account(seller);
        if (from == null || to == null) return "bank_account";
        if (buyer.equals(seller) || amount < 1 || amount > MAX_OPERATION_UNITS) return "invalid";
        if (from.balance < amount) return "bank_funds";
        if (incomingRoom(to) < amount) return "bank_limit";
        boolean wasDirty = isDirty();
        var sale = moveCoins(UUID.randomUUID(), Type.MARKET_SALE, from, to, amount, note, now, null);
        if (operation == null) {
            state.deliverySales.put(listing, buyer);
            state.deliverySaleReceipts.put(listing, sale.id);
        } else state.deliveryParts.put(operation, new DeliveryPart(listing, buyer, amount, sale.id));
        try {
            persistMarketplace(server);
            return "";
        } catch (IOException | RuntimeException failure) {
            state.accounts.put(from.id, from);
            state.accounts.put(to.id, to);
            state.entries.remove(sale.id);
            if (operation == null) {
                state.deliverySales.remove(listing);
                state.deliverySaleReceipts.remove(listing);
            }
            else state.deliveryParts.remove(operation);
            setDirty(wasDirty);
            LoggerFactory.getLogger(BankMod.ID).warn("Could not save marketplace purchase {}", listing, failure);
            return "bank_unavailable";
        }
    }

    private void persistMarketplace(MinecraftServer server) throws IOException {
        var folder = Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("data"));
        var tag = new CompoundTag();
        tag.put("data", save(new CompoundTag(), server.registryAccess()));
        NbtUtils.addCurrentDataVersion(tag);
        var temporary = Files.createTempFile(folder, "slate-bank-sale-", ".tmp");
        try {
            NbtIo.writeCompressed(tag, temporary);
            Files.move(temporary, folder.resolve("slate_bank.dat"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        setDirty(false);
    }

    private Entry moveCoins(UUID id, Type type, Account from, Account to, long amount, String note, long now, UUID request) {
        require(from.balance >= amount, "Insufficient balance.");
        require(incomingRoom(to) >= amount, "The recipient's account limit was reached.");
        var entry = new Entry(id, type, from.id, to.id, amount, from.balance - amount, to.balance + amount, note, "", now, request);
        state.accounts.put(from.id, from.withBalance(entry.outBalance));
        state.accounts.put(to.id, to.withBalance(entry.inBalance));
        record(entry);
        return entry;
    }

    private long incomingRoom(Account account) {
        long reserved = 0;
        for (var hold : state.deliveryHolds.values()) {
            if (hold.owner.equals(account.id)) reserved += hold.amount;
        }
        return MAX_BALANCE - account.balance - reserved;
    }

    String rewardLimit(UUID player, Rule rule, long now) {
        Account account = account(player);
        if (account == null) return "Open a Bank account first.";
        if (!rule.active || state.paused) return "Payouts paused.";
        if (incomingRoom(account) < rule.payout) return "Account limit reached.";
        if (rule.kind == Kind.ADVANCEMENT && wasRewarded(player, rule.id)) return "Already paid.";
        int userClaims = claimsToday(player, rule.id, now);
        if (rule.goal(Kind.LOGIN) != null && userClaims > 0) return "Check-in already paid today.";
        if (userClaims >= rule.playerLimit) return "Daily limit reached.";
        if (paidToday(rule.id, now) + rule.payout > rule.budget) return "Server budget reached.";
        if (state.treasury < rule.payout) return "Awaiting treasury funds.";
        return "";
    }

    long paidToday(String rule, long now) {
        indexPayouts(now);
        var stats = payouts.get(rule);
        return stats == null ? 0 : stats.spent;
    }

    int claimsToday(UUID player, String rule, long now) {
        indexPayouts(now);
        var stats = payouts.get(rule);
        return stats == null ? 0 : stats.counts.getOrDefault(player, 0);
    }

    private boolean wasRewarded(UUID player, String rule) {
        for (var entry : entries()) {
            if (entry.type == Type.REWARD && rule.equals(entry.rule) && player.equals(entry.recipient)) return true;
        }
        return false;
    }

    private void indexPayouts(long now) {
        long today = dayStart(now);
        if (today == indexedDay) return;
        indexedDay = today;
        payouts.clear();
        for (var entry : entries()) {
            if (entry.type == Type.REWARD && entry.time >= indexedDay && entry.time < indexedDay + UTC_DAY_MILLIS) addPayout(entry);
        }
    }

    private void addPayout(Entry entry) {
        var stats = payouts.computeIfAbsent(entry.rule, ignored -> new DailyPayouts());
        stats.spent += entry.amount;
        stats.counts.merge(entry.recipient, 1, Integer::sum);
    }

    boolean eventReady(UUID player, String rule) {
        var completions = state.events.getOrDefault(player, Map.of()).get(rule);
        if (completions == null) return false;
        long claimed = 0;
        for (Entry entry : entries()) {
            if (entry.type == Type.REWARD && rule.equals(entry.rule) && player.equals(entry.recipient)) claimed++;
        }
        return completions.size() > claimed;
    }

    boolean registerEvent(UUID player, String id, String completion) {
        Rule rule = rule(id);
        require(rule != null && rule.goal(Kind.EVENT) != null, "Event reward rule not found.");
        require(account(player) != null, "Player does not have a Bank account.");
        var completions = state.events.computeIfAbsent(player, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(id, ignored -> new ArrayList<>());
        if (completions.contains(completion)) return false;
        completions.add(completion);
        setDirty();
        return true;
    }

    int progress(UUID player, Rule rule, Kind kind, long now) {
        var saved = state.counters.getOrDefault(player, Map.of()).get(rule.id);
        if (saved != null) {
            return !rule.resetsDaily() || saved.day == dayStart(now) ? saved.values.getOrDefault(kind, 0) : 0;
        }
        if (rule.resetsDaily()) return 0;
        Progress previous = state.progress.getOrDefault(player, Map.of()).get(rule.id);
        if (previous == null) return 0;
        return kind == Kind.MINING ? previous.mined : kind == Kind.HUNTING ? previous.hunted : 0;
    }

    void mine(UUID player, Rule rule, Goal goal, String position, boolean placed, long now) {
        if (rule.automatic) {
            if (placed || !rewardLimit(player, rule, now).isEmpty()) return;
        } else if (progress(player, rule, goal.kind, now) >= goal.units()) return;
        long start = dayStart(now);
        var day = state.minedToday.get(rule.id);
        if (day == null || day.start != start) {
            day = new MinedDay(start, new HashSet<>());
            state.minedToday.put(rule.id, day);
        }
        if (!day.positions.add(position)) return;
        if (rule.automatic) {
            pay(UUID.randomUUID(), Type.REWARD, player, account(player), rule.payout, rule.title, rule.id, now);
        } else {
            advance(player, rule, goal, 1, now);
        }
    }

    void markPlaced(String dimension, long position, String block) {
        var blocks = state.placedBlocks.computeIfAbsent(dimension, ignored -> new HashMap<>());
        if (!Objects.equals(blocks.put(position, block), block)) setDirty();
    }

    String forgetPlacement(String dimension, long position) {
        var blocks = state.placedBlocks.get(dimension);
        if (blocks == null) return null;
        var block = blocks.remove(position);
        if (block != null) {
            if (blocks.isEmpty()) state.placedBlocks.remove(dimension);
            setDirty();
        }
        return block;
    }

    void advance(UUID player, Rule rule, Goal goal, int amount, long now) {
        int previous = progress(player, rule, goal.kind, now);
        if (previous >= goal.units() || amount <= 0) return;
        counters(player, rule, now).values.put(goal.kind, previous + Math.min(amount, goal.units() - previous));
        setDirty();
    }

    private Counters counters(UUID player, Rule rule, long now) {
        var counts = state.counters.computeIfAbsent(player, ignored -> new LinkedHashMap<>());
        Counters existing = counts.get(rule.id);
        long day = dayStart(now);
        if (existing != null && (!rule.resetsDaily() || existing.day == day)) return existing;
        var values = new EnumMap<Kind, Integer>(Kind.class);
        for (var goal : rule.objectives()) {
            if (goal.kind.counted()) values.put(goal.kind, progress(player, rule, goal.kind, now));
        }
        var updated = new Counters(day, values);
        counts.put(rule.id, updated);
        var legacy = state.progress.get(player);
        if (legacy != null) {
            legacy.remove(rule.id);
            if (legacy.isEmpty()) state.progress.remove(player);
        }
        return updated;
    }

    void reward(UUID id, UUID player, Rule rule, long now) {
        for (var goal : rule.objectives()) {
            if (!goal.kind.counted()) continue;
            var values = counters(player, rule, now).values;
            values.put(goal.kind, Math.max(0, values.getOrDefault(goal.kind, 0) - goal.units()));
        }
        pay(id, Type.REWARD, player, account(player), rule.payout, rule.title, rule.id, now);
    }

    Entry grant(UUID id, UUID actor, Recipient recipient, long amount, String reason, long now) {
        if (replay(id, actor, Type.GRANT)) {
            var saved = entry(id);
            require(saved.recipient.equals(recipient.id) && saved.amount == amount && saved.note.equals(reason),
                    "Operation ID is already in use.");
            return saved;
        }
        requireAmount(amount);
        require(!state.paused, "Payouts paused.");
        require(state.treasury >= amount, "The treasury does not have enough coins.");
        Account target = account(recipient.id);
        require(target == null || incomingRoom(target) >= amount, "The recipient's account limit was reached.");
        if (target == null) target = issue(recipient.id, recipient.name);
        return pay(id, Type.GRANT, actor, target, amount, reason, "", now);
    }

    private Entry pay(UUID id, Type type, UUID actor, Account target, long amount, String note, String rule, long now) {
        long after = target.balance + amount;
        state.treasury -= amount;
        state.accounts.put(target.id, target.withBalance(after));
        var entry = new Entry(id, type, actor, target.id, amount, state.treasury, after, note, rule, now, null);
        record(entry);
        return entry;
    }

    void fund(UUID id, UUID actor, long amount, String reason, long now) {
        if (replay(id, actor, Type.FUND)) return;
        requireAmount(amount);
        require(state.treasury <= MAX_BALANCE - amount, "Treasury limit reached.");
        state.treasury += amount;
        record(new Entry(id, Type.FUND, actor, null, amount, 0, state.treasury, reason, "", now, null));
    }

    void configureRefill(UUID id, UUID actor, boolean enabled, long target, long now) {
        if (replay(id, actor, Type.REFILL_SETTINGS)) return;
        require(target >= (enabled ? UNITS_PER_COIN : 0) && target <= MAX_OPERATION_UNITS,
                "Enter a treasury target from 1 to 1,000,000 coins.");
        state.refillEnabled = enabled;
        state.refillTarget = target;
        String note = enabled ? "Daily target: " + target + " coins" : "Daily refill disabled";
        record(new Entry(id, Type.REFILL_SETTINGS, actor, null, 0, 0, state.treasury, note, "", now, null));
        refillTreasury(now);
    }

    void refillTreasury(long now) {
        if (!state.refillEnabled) return;
        long today = dayStart(now);
        if (state.refillDay >= today) return;
        // Even a check above the target consumes today's refill. A later payout must not replenish it again.
        state.refillDay = today;
        long amount = state.refillTarget - state.treasury;
        if (amount > 0) {
            long before = state.treasury;
            state.treasury = state.refillTarget;
            record(new Entry(UUID.randomUUID(), Type.REFILL, null, null, amount, before, state.treasury,
                    "Daily treasury refill", "", now, null));
        } else {
            setDirty();
        }
    }

    void setPaused(UUID id, UUID actor, boolean paused, long now) {
        if (replay(id, actor, Type.PAUSE)) return;
        state.paused = paused;
        record(new Entry(id, Type.PAUSE, actor, null, 0, 0, 0, paused ? "Paused" : "Resumed", "", now, null));
    }

    void saveRule(UUID id, UUID actor, Rule rule, long now) {
        if (replay(id, actor, Type.RULE)) return;
        Rule existing = rule(rule.id);
        require(existing == null || existing.kind == rule.kind && Objects.equals(existing.dimension, rule.dimension)
                        && existing.automatic == rule.automatic && existing.resetsDaily() == rule.resetsDaily() && sameTargets(existing, rule),
                "Create a new rule to change its goals, dimension, schedule or payout method.");
        require(existing != null || state.rules.size() < 64, "The server already has 64 reward rules.");
        state.rules.put(rule.id, rule);
        record(new Entry(id, Type.RULE, actor, null, 0, 0, 0, rule.title, rule.id, now, null));
    }

    private static boolean sameTargets(Rule left, Rule right) {
        var existing = left.objectives();
        var updated = right.objectives();
        if (existing.size() != updated.size()) return false;
        for (var goal : existing) {
            var other = right.goal(goal.kind);
            if (other == null || !Objects.equals(goal.source, other.source)) return false;
        }
        return true;
    }

    private void record(Entry entry) {
        state.entries.put(entry.id, entry);
        if (entry.type == Type.REWARD && entry.time >= indexedDay && entry.time < indexedDay + UTC_DAY_MILLIS) addPayout(entry);
        setDirty();
    }

    private static long dayStart(long now) {
        LocalDate date = Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC).toLocalDate();
        return date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    static void requireAmount(long amount) {
        require(amount > 0 && amount <= MAX_OPERATION_UNITS, "Enter an amount from 0.01 to 1,000,000 coins.");
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new Rejected(message);
    }

    static final class Rejected extends RuntimeException {
        Rejected(String message) { super(message); }
    }
}
