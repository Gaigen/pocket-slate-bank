package com.gaigen.slatebank;

import com.gaigen.slatebank.client.BankClientPlatform;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.function.Consumer;

@Mod(BankMod.ID)
public final class BankPlatform {
    private static Consumer<BankPackets.View> clientReceiver = packet -> {};

    public BankPlatform(IEventBus modBus) {
        modBus.addListener(BankPlatform::payloads);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> BankMod.commands(event.getDispatcher()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) BankMod.join(player);
        });
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> BankMod.tick(event.getServer()));
        if (FMLEnvironment.dist == Dist.CLIENT) BankClientPlatform.init(modBus);
    }

    private static void payloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToServer(BankPackets.Request.TYPE, BankPackets.Request.CODEC, (packet, context) -> {
            if (context.player() instanceof ServerPlayer player) BankMod.receive(player, packet);
        });
        registrar.playToClient(BankPackets.View.TYPE, BankPackets.View.CODEC,
                (packet, context) -> clientReceiver.accept(packet));
    }

    public static void receiveOnClient(Consumer<BankPackets.View> callback) { clientReceiver = callback; }

    static boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type) {
        return NetworkRegistry.hasChannel(player.connection, type.id());
    }

    static void send(ServerPlayer player, CustomPacketPayload packet) { player.connection.send(packet); }
}
