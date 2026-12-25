package io.github.aeterna.mixin;

import java.util.List;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntityRenderer.class)
public interface LivingEntityRendererAccess {
   @Accessor("layers")
   List<RenderLayer<?, ?>> aeterna$layers();

   @Invoker("isShaking")
   boolean aeterna$isShaking(LivingEntityRenderState state);
}
