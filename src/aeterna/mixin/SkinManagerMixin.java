package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.gui.HudVersions;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.resources.SkinManager;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Wakes the retained tab layer the frame a pending player skin finishes downloading instead of polling every player's skin once per tick (L01).
@Mixin(SkinManager.class)
abstract class SkinManagerMixin {
   @ModifyReturnValue(
      method = "get(Lcom/mojang/authlib/GameProfile;)Ljava/util/concurrent/CompletableFuture;",
      at = @At("RETURN")
   )
   private CompletableFuture<Optional<PlayerSkin>> aeterna$bumpTabOnSkinComplete(CompletableFuture<Optional<PlayerSkin>> future) {
      if (future != null && !future.isDone()) {
         future.whenComplete((v, t) -> HudVersions.bumpTabSkin());
      }
      return future;
   }
}
