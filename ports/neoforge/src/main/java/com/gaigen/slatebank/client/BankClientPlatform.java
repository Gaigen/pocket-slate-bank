package com.gaigen.slatebank.client;

import com.gaigen.slatebank.BankMod;
import com.gaigen.slatebank.BankPackets;
import com.gaigen.slatebank.BankPlatform;
import com.retroconsolemedia.api.neoforge.RegisterPhoneModulesEvent;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

public final class BankClientPlatform {
    private BankClientPlatform() {}

    public static void init(IEventBus modBus) {
        BankPlatform.receiveOnClient(LauncherBank::receive);
        modBus.addListener((RegisterPhoneModulesEvent event) -> event.register(BankMod.ID, BankApp::new));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> LauncherBank.tick(Minecraft.getInstance()));
        NeoForge.EVENT_BUS.addListener((ScreenEvent.KeyPressed.Pre event) -> {
            if (!LauncherBank.allowKey(event.getScreen(), event.getKeyCode())) event.setCanceled(true);
        });
    }

    static boolean send(BankPackets.Request packet) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !NetworkRegistry.hasChannel(connection, packet.type().id())) return false;
        connection.send(packet);
        return true;
    }

    static String modName(String namespace) {
        return ModList.get().getModContainerById(namespace)
                .map(container -> container.getModInfo().getDisplayName()).orElse(namespace);
    }
}
