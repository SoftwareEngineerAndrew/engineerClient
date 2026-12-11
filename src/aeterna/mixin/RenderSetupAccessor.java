package io.github.aeterna.mixin;

import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
   @Accessor("oitPipelineSet")
   @Nullable OitPipelineSet aeterna$oitPipelineSet();

   @Accessor("layeringTransform")
   LayeringTransform aeterna$layeringTransform();

   @Accessor("textureTransform")
   TextureTransform aeterna$textureTransform();

   // P01 step 1: values are RenderSetup$TextureBinding (package-private record; read through TextureBindingAccessor)
   @Accessor("textures")
   java.util.Map<String, ?> aeterna$textures();
}
