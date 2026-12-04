package io.github.aeterna.mixin;

import io.github.aeterna.RendererCacheHolder;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.EntityType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityType.class)
abstract class EntityTypeMixin implements RendererCacheHolder {
   @Unique
   private @Nullable EntityRenderer<?, ?> aeterna$cachedRenderer;

   @Unique
   private @Nullable Object aeterna$cachedDispatcher;

   @Unique
   private int aeterna$cachedEpoch;

   @Override
   public @Nullable EntityRenderer<?, ?> aeterna$cachedRenderer() {
      return this.aeterna$cachedRenderer;
   }

   @Override
   public @Nullable Object aeterna$cachedDispatcher() {
      return this.aeterna$cachedDispatcher;
   }

   @Override
   public int aeterna$cachedEpoch() {
      return this.aeterna$cachedEpoch;
   }

   @Override
   public void aeterna$setCachedRenderer(Object dispatcher, int epoch, EntityRenderer<?, ?> renderer) {
      this.aeterna$cachedDispatcher = dispatcher;
      this.aeterna$cachedEpoch = epoch;
      this.aeterna$cachedRenderer = renderer;
   }
}
