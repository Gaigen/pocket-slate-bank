package com.gaigen.slatebank.mixin;

import com.gaigen.slatebank.BankGameplay;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PistonMovingBlockEntity.class)
abstract class BankPistonMixin {
    @Unique private boolean slateBank$newMove;

    @Inject(method = "<init>(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;ZZ)V", at = @At("RETURN"))
    private void slateBank$startMove(BlockPos pos, BlockState state, BlockState moved, Direction direction,
                                    boolean extending, boolean source, CallbackInfo callback) {
        slateBank$newMove = !source;
    }

    @Inject(method = "setLevel", at = @At("RETURN"))
    private void slateBank$carryPlacement(Level level, CallbackInfo callback) {
        if (!slateBank$newMove || !(level instanceof ServerLevel serverLevel)) return;
        slateBank$newMove = false;
        var piston = (PistonMovingBlockEntity) (Object) this;
        BlockPos to = piston.getBlockPos();
        BlockPos from = to.relative(piston.getMovementDirection().getOpposite());
        BankGameplay.moved(serverLevel, piston.getMovedState().getBlock(), from, to);
    }
}
