package com.gaigen.slatebank.client.mixin;

import com.gaigen.slatebank.client.LauncherBank;
import com.google.gson.JsonElement;
import com.retroconsoleweb.BrowserSurface;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "com.retroconsolemedia.client.PhoneBrowserScreen", remap = false)
abstract class BankSurfaceMixin implements LauncherBank.Surface {
    @Shadow @Final private BrowserSurface surface;

    @Override
    public void slateBank$send(String event, JsonElement value) {
        surface.sendLocalEvent(event, value);
    }
}
