package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.function.Supplier;
import io.github.aeterna.gui.HudVersions;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.resources.SkinManager;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// P66: the still-downloading branch's supplier (createLookup's third return, javap @79) is taken once its future completed
// (SkinLookupResolve). @Local: the method's only CompletableFuture local (LVT slot 3, "future").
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

   @ModifyReturnValue(method = "createLookup", at = @At(value = "RETURN", ordinal = 2))
   private Supplier<PlayerSkin> aeterna$resolveOnce(Supplier<PlayerSkin> lookup, @Local CompletableFuture<Optional<PlayerSkin>> future) {
      return io.github.aeterna.SkinLookupResolve.wrap(future, lookup);
   }
}
