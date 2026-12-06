package com.engineerclient.mixin;

import com.engineerclient.misc.NoGhostHeads;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Runs inside MultiPlayerGameMode.useItemOn's prediction; SUCCESS = same as a placed block (swing, no extra UseItem packet).
@Mixin(BlockItem.class)
public class NoGhostHeadsMixin {
    @Inject(method = "place(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;", at = @At("HEAD"), cancellable = true)
    private void ec$noGhostHead(BlockPlaceContext ctx, CallbackInfoReturnable<InteractionResult> cir) {
        if (ctx.getLevel().isClientSide() && NoGhostHeads.skip(ctx.getItemInHand())) cir.setReturnValue(InteractionResult.SUCCESS);
    }
}
