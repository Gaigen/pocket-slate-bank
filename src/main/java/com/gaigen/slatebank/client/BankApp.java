package com.gaigen.slatebank.client;

import com.gaigen.slatebank.BankMod;
import com.retroconsolemedia.api.client.PhoneApp;
import com.retroconsolemedia.api.client.PhoneAppRegistrar;
import com.retroconsolemedia.api.client.PhoneModule;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class BankApp implements PhoneModule {
    @Override public void registerApps(PhoneAppRegistrar apps) {
        apps.register(new PhoneApp(BankMod.id("bank"), Component.translatable("slate_bank.title"),
                BankMod.id("textures/gui/bank.png"), context -> new UnavailableScreen(context.home())));
    }

    private static final class UnavailableScreen extends Screen {
        private final Screen home;

        UnavailableScreen(Screen home) {
            super(Component.translatable("slate_bank.title"));
            this.home = home;
        }

        @Override protected void init() {
            addRenderableWidget(Button.builder(Component.translatable("gui.back"), button -> onClose())
                    .bounds(width / 2 - 48, height / 2 + 11, 96, 20).build());
        }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            super.render(graphics, mouseX, mouseY, delta);
            graphics.drawCenteredString(font, Component.translatable("slate_bank.chromium_required"),
                    width / 2, height / 2 - 14, 0xFFE9F2E6);
        }

        @Override public void onClose() { minecraft.setScreen(home); }
    }
}
