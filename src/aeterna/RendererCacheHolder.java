package io.github.aeterna;

import net.minecraft.client.renderer.entity.EntityRenderer;
import org.jspecify.annotations.Nullable;

public interface RendererCacheHolder {
   @Nullable EntityRenderer<?, ?> aeterna$cachedRenderer();

   @Nullable Object aeterna$cachedDispatcher();

   int aeterna$cachedEpoch();

   void aeterna$setCachedRenderer(Object dispatcher, int epoch, EntityRenderer<?, ?> renderer);

   // EntityCullPredicate's renderer profile; valid only with the cached renderer, cleared whenever that is replaced
   @Nullable Object aeterna$cullProfile();

   void aeterna$setCullProfile(Object profile);
}
