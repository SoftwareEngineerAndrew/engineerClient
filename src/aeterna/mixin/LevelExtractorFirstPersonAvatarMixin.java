package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.FirstPersonAvatar;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Q06 (FirstPersonAvatar): the local player's state for first-person hands. Once per frame, allocation-free, so a @Redirect (no
// installed mod targets this call: Debugify's mc217716 hook in extractPlayerState is on the nausea check).
@Mixin(LevelExtractor.class)
abstract class LevelExtractorFirstPersonAvatarMixin {
   @Shadow
   private EntityRenderState extractEntity(Entity entity, float partialTick) {
      throw new AssertionError();
   }

   @Redirect(
      method = "extractPlayerState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;")
   )
   private EntityRenderState aeterna$firstPersonAvatar(LevelExtractor self, Entity entity, float pt, @Local(argsOnly = true) Camera camera) {
      if (entity instanceof LocalPlayer player && FirstPersonAvatar.eligible(player, camera)) {
         AvatarRenderState mine = FirstPersonAvatar.extract(player, pt);
         if (mine != null) {
            if (FirstPersonAvatar.shadow) {
               FirstPersonAvatar.compare(mine, this.extractEntity(entity, pt));
            }
            return mine;
         }
      }
      FirstPersonAvatar.vanilla++;
      return this.extractEntity(entity, pt);
   }
}
