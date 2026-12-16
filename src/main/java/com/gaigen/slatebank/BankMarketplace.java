package com.gaigen.slatebank;

import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/** Server-thread bridge for optional Pocket Slate Delivery purchases. */
public final class BankMarketplace {
    private BankMarketplace() {}

    public static boolean hasAccount(MinecraftServer server, UUID player) {
        return BankLedger.get(server).account(player) != null;
    }

    public static UUID buyer(MinecraftServer server, UUID listing) {
        return BankLedger.get(server).deliveryBuyer(listing);
    }

    public static String playerName(MinecraftServer server, UUID player) {
        return BankLedger.get(server).name(player);
    }

    public static UUID receipt(MinecraftServer server, UUID deliveryEvent) {
        return BankLedger.get(server).deliveryReceipt(deliveryEvent);
    }

    public static boolean canReceive(MinecraftServer server, UUID player, long amount) {
        return canReceiveUnits(server, player, BankLedger.units(amount));
    }

    public static boolean canReceiveUnits(MinecraftServer server, UUID player, long amount) {
        return BankLedger.get(server).canReceive(player, amount);
    }

    public static String escrowState(MinecraftServer server, UUID listing) {
        return BankLedger.get(server).deliveryState(listing);
    }

    public static UUID escrowRecipient(MinecraftServer server, UUID listing) {
        return BankLedger.get(server).deliveryRecipient(listing);
    }

    public static String reserve(MinecraftServer server, UUID listing, UUID payer, long amount, String note) {
        return reserveUnits(server, listing, payer, BankLedger.units(amount), note);
    }

    public static String reserveUnits(MinecraftServer server, UUID listing, UUID payer, long amount, String note) {
        return BankLedger.get(server).reserveDelivery(server, listing, payer, amount, note, System.currentTimeMillis());
    }

    public static String payPart(MinecraftServer server, UUID listing, UUID operation, UUID recipient, long amount) {
        return BankLedger.get(server).payDeliveryPart(server, listing, operation, recipient, amount, System.currentTimeMillis());
    }

    public static boolean partPaid(MinecraftServer server, UUID listing, UUID operation, UUID recipient, long amount) {
        return BankLedger.get(server).deliveryPartPaid(listing, operation, recipient, amount);
    }

    public static boolean partSeen(MinecraftServer server, UUID operation) {
        return BankLedger.get(server).deliveryPartSeen(operation);
    }

    public static String finish(MinecraftServer server, UUID listing, UUID recipient) {
        return BankLedger.get(server).finishDelivery(server, listing, recipient, System.currentTimeMillis());
    }

    public static String settle(MinecraftServer server, UUID listing, UUID buyer, UUID seller, long price, String note) {
        // Persist the debit before Delivery publishes an item claim. The listing can be finished from the saved debit after a restart.
        return BankLedger.get(server).settleDelivery(server, listing, buyer, seller, BankLedger.units(price), note, System.currentTimeMillis());
    }

    public static String buyPart(MinecraftServer server, UUID listing, UUID operation, UUID buyer, UUID seller, long amount, String note) {
        return BankLedger.get(server).settleDelivery(server, listing, operation, buyer, seller, amount, note, System.currentTimeMillis());
    }
}
