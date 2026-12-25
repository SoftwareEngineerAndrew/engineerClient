package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GameRenderer.class)
public interface GameRendererHudAccessor {
   @Accessor("mainRenderTarget")
   RenderTarget aeterna$getMainRenderTarget();

   @Accessor("mainRenderTarget")
   @Mutable
   void aeterna$setMainRenderTarget(RenderTarget target);

   @Accessor("guiRenderer")
   GuiRenderer aeterna$getGuiRenderer();
}
