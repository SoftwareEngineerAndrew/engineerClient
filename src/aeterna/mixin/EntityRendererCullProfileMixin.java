package io.github.aeterna.mixin;

import io.github.aeterna.culling.CullProfileHolder;
import net.minecraft.client.renderer.entity.EntityRenderer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// The culling prefilter's per-renderer-class profile kept on the renderer itself: one field read per entity per frame instead of a
// ClassValue lookup (prof R1: that lookup took ClassValue's getFromBackup slow path on every call, about 4 us per frame).
@Mixin(EntityRenderer.class)
abstract class EntityRendererCullProfileMixin implements CullProfileHolder {
   @Unique
   private @Nullable Object aeterna$cullProfile;

   @Override
   public @Nullable Object aeterna$cullProfile() {
      return this.aeterna$cullProfile;
   }

   @Override
   public void aeterna$setCullProfile(Object profile) {
      this.aeterna$cullProfile = profile;
   }
}
