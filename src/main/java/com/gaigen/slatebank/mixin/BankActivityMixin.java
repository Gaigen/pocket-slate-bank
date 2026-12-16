package com.gaigen.slatebank.mixin;

import com.gaigen.slatebank.BankGameplay;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.Stats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
abstract class BankActivityMixin {
    @Inject(method = "doTick", at = @At("RETURN"))
    private void slateBank$recordPlayTime(CallbackInfo callback) {
        BankGameplay.playTick((ServerPlayer) (Object) this);
    }

    @Inject(method = "awardStat", at = @At("RETURN"))
    private void slateBank$recordFish(Stat<?> stat, int amount, CallbackInfo callback) {
        if (stat.getType() == Stats.CUSTOM && Stats.FISH_CAUGHT.equals(stat.getValue())) {
            BankGameplay.fished((ServerPlayer) (Object) this, amount);
        }
    }
}
