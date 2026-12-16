package com.gaigen.slatebank;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

public final class BankPlatform implements ModInitializer {
    @Override public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) -> BankMod.commands(dispatcher));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> BankMod.join(handler.player));
        ServerTickEvents.END_SERVER_TICK.register(BankMod::tick);
        PayloadTypeRegistry.playC2S().register(BankPackets.Request.TYPE, BankPackets.Request.CODEC);
        PayloadTypeRegistry.playS2C().register(BankPackets.View.TYPE, BankPackets.View.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(BankPackets.Request.TYPE,
                (packet, context) -> BankMod.receive(context.player(), packet));
    }

    static boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type) {
        return ServerPlayNetworking.canSend(player, type);
    }

    static void send(ServerPlayer player, CustomPacketPayload packet) { ServerPlayNetworking.send(player, packet); }
}
