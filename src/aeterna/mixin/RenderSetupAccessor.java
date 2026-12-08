package io.github.aeterna.mixin;
import net.minecraft.client.renderer.oit.OitPipelineSet; import net.minecraft.client.renderer.rendertype.*; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
   @Accessor("oitPipelineSet") @Nullable OitPipelineSet aeterna$oitPipelineSet();
   @Accessor("layeringTransform") LayeringTransform aeterna$layeringTransform();
   @Accessor("textureTransform") TextureTransform aeterna$textureTransform();
}
