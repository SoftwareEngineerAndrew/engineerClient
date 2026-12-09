package com.adm.mixin.mixins;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.adm.events.core.PostGuard;
import com.adm.events.BlockClickEvent;
import com.adm.events.BlockInteractEvent;
import com.adm.events.EntityInteractEvent;
import com.engineerclient.terminals.TermSolver;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Shadow
    @Nullable
    public HitResult hitResult;

    @Inject(method = "startAttack", at = @At("HEAD"))
    private void onBlockAttack(CallbackInfoReturnable<Boolean> cir) {
        if (this.hitResult instanceof BlockHitResult blockHitResult && PostGuard.wants(BlockClickEvent.class)) new BlockClickEvent(blockHitResult.getBlockPos()).postAndCatch();
    }

    @Inject(method = "startUseItem", at = @At("HEAD"))
    private void onBlockUse(CallbackInfo ci) {
        if (this.hitResult instanceof BlockHitResult blockHitResult && PostGuard.wants(BlockClickEvent.class)) new BlockClickEvent(blockHitResult.getBlockPos()).postAndCatch();
    }

    @Inject(method = "startUseItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;useItemOn(Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"), cancellable = true)
    private void cancelBlockUse(CallbackInfo ci) {
        if (!(this.hitResult instanceof BlockHitResult blockHitResult)) return;
        if (PostGuard.wants(BlockInteractEvent.class) && new BlockInteractEvent(blockHitResult.getBlockPos()).postAndCatch()) ci.cancel();
    }

    @Inject(method = "startUseItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;interact(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"), cancellable = true)
    private void cancelEntityUse(CallbackInfo ci) {
        if (!(this.hitResult instanceof EntityHitResult entityHitResult)) return;
        if (PostGuard.wants(EntityInteractEvent.class) && new EntityInteractEvent(entityHitResult.getLocation(), entityHitResult.getEntity()).postAndCatch()) ci.cancel();
    }

    @ModifyExpressionValue(method = "resizeGui", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;"))
    private Object modifyGuiScaleValue(Object original) {
        return TermSolver.getOverridesGuiScale() ? TermSolver.getTermSize() : original;
    }
}