package com.gaigen.slatebank.mixin;

import com.gaigen.slatebank.BankGameplay;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockItem.class)
abstract class BankPlacementMixin {
    @Inject(method = "placeBlock", at = @At("RETURN"))
    private void slateBank$recordPlacement(BlockPlaceContext context, BlockState state, CallbackInfoReturnable<Boolean> result) {
        if (result.getReturnValueZ() && context.getLevel() instanceof ServerLevel level) {
            BankGameplay.placed(level, state.getBlock(), context.getClickedPos());
        }
    }
}
