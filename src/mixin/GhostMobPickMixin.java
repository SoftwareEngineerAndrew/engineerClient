package com.engineerclient.mixin;

import com.engineerclient.dungeon.GhostMobs;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.function.Predicate;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Ghost Mobs Unclickable: both crosshair picks (pick -> getEntityHitResult, AttackRange.getClosesetHit) read CAN_BE_PICKED;
// a ghost is skipped so the hit lands on what is really there. Prebuilt predicate: no allocation.
@Mixin(LocalPlayer.class)
public abstract class GhostMobPickMixin {
   @ModifyExpressionValue(method = {"pick", "raycastHitResult"}, at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/EntitySelector;CAN_BE_PICKED:Ljava/util/function/Predicate;"))
   private Predicate<Entity> ec$skipGhosts(Predicate<Entity> original) {
      return GhostMobs.pickPredicate(original);
   }
}
