package io.github.aeterna;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;

public interface FastRendererAccess {
   EntityRenderer<?, ?> aeterna$fastRendererAccess(Entity entity);

   EntityRenderer<?, ?> aeterna$fastStateRendererAccess(EntityRenderState state);

   int aeterna$rendererEpoch();
}
