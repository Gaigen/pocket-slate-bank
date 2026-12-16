package com.gaigen.slatebank.mixin;

import com.gaigen.slatebank.BankGameplay;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
abstract class BankKillMixin {
    @Inject(method = "awardKillScore", at = @At("RETURN"))
    private void slateBank$recordKill(Entity killed, int score, DamageSource source, CallbackInfo callback) {
        BankGameplay.hunted((ServerPlayer) (Object) this, killed);
    }
}
