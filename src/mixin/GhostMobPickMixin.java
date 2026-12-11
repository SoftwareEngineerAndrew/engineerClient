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
   // pick(Entity, double, double, float) is private static (26.3 javap): its handler must be static too
   @ModifyExpressionValue(method = "pick", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/EntitySelector;CAN_BE_PICKED:Ljava/util/function/Predicate;"))
   private static Predicate<Entity> ec$skipGhostsPick(Predicate<Entity> original) {
      return GhostMobs.pickPredicate(original);
   }

   @ModifyExpressionValue(method = "raycastHitResult", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/EntitySelector;CAN_BE_PICKED:Ljava/util/function/Predicate;"))
   private Predicate<Entity> ec$skipGhostsRaycast(Predicate<Entity> original) {
      return GhostMobs.pickPredicate(original);
   }
}
