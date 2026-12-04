package io.github.aeterna.mixin;

import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AvatarRenderer.class)
public interface AvatarRendererInvoker {
   @Invoker("extractFlightData")
   void aeterna$extractFlightData(Avatar var1, AvatarRenderState var2, float var3);

   @Invoker("extractCapeState")
   void aeterna$extractCapeState(Avatar var1, AvatarRenderState var2, float var3);
}
