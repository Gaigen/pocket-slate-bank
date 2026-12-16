package com.gaigen.slatebank.client;

import com.gaigen.slatebank.BankPackets;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.loader.api.FabricLoader;

public final class BankClientPlatform implements ClientModInitializer {
    @Override public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(BankPackets.View.TYPE,
                (packet, context) -> LauncherBank.receive(packet));
        ClientTickEvents.END_CLIENT_TICK.register(LauncherBank::tick);
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof LauncherBank.Surface) {
                ScreenKeyboardEvents.allowKeyPress(screen).register((current, key, scan, mods) ->
                        LauncherBank.allowKey(current, key));
            }
        });
    }

    static boolean send(BankPackets.Request packet) {
        if (!ClientPlayNetworking.canSend(BankPackets.Request.TYPE)) return false;
        ClientPlayNetworking.send(packet);
        return true;
    }

    static String modName(String namespace) {
        return FabricLoader.getInstance().getModContainer(namespace)
                .map(container -> container.getMetadata().getName()).orElse(namespace);
    }
}
