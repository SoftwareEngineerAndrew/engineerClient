package adm.mixin;

import adm.ec.events.BlockUpdateEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import adm.features.performance.DungeonCull;
import adm.features.performance.FramePacer;
import adm.features.puzzles.CreeperBeams;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
public class DungeonBlockHookMixin {
    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z", at = @At("HEAD"))
    private void adm$onBlockChange(BlockPos pos, BlockState newState, int flags, int recursion, CallbackInfoReturnable<Boolean> cir) {
        if (CreeperBeams.active) CreeperBeams.onBlockChange(pos, newState);
        boolean wantEvent = PostGuard.wants(BlockUpdateEvent.class);
        if (!DungeonCull.inDungeonClear && !wantEvent) return;
        BlockState oldState = ((ClientLevel) (Object) this).getBlockState(pos);
        if (oldState != newState) {
            if (DungeonCull.inDungeonClear) {
                DungeonCull.onBlockChanged(pos.getX(), pos.getY(), pos.getZ(), oldState.canOcclude(), newState.canOcclude());
            }
            if (wantEvent) {
                EventBus.INSTANCE.postAndCatch(new BlockUpdateEvent(pos, oldState, newState));
            }
        }
    }

    @Inject(method = "setServerVerifiedBlockState", at = @At("HEAD"))
    private void adm$onServerBlockChange(BlockPos pos, BlockState newState, int flags, CallbackInfo ci) {
        if (CreeperBeams.active) CreeperBeams.onBlockChange(pos, newState);
        boolean wantEvent = PostGuard.wants(BlockUpdateEvent.class);
        if (!DungeonCull.inDungeonClear && !wantEvent) return;
        BlockState oldState = ((ClientLevel) (Object) this).getBlockState(pos);
        if (oldState != newState) {
            if (DungeonCull.inDungeonClear) {
                DungeonCull.onBlockChanged(pos.getX(), pos.getY(), pos.getZ(), oldState.canOcclude(), newState.canOcclude());
            }
            if (wantEvent) {
                EventBus.INSTANCE.postAndCatch(new BlockUpdateEvent(pos, oldState, newState));
            }
        }
    }

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void adm$skipStaticStandTick(Entity entity, CallbackInfo ci) {
        if (FramePacer.shouldSkipEntityTick(entity)) {
            ci.cancel();
        }
    }
}
