package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiItemCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiGraphicsExtractor.ScissorStack;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiGraphicsExtractor.class)
abstract class GuiGraphicsItemMixin {
   @Shadow
   @Final
   private Minecraft minecraft;

   @Shadow
   @Final
   private Matrix3x2fStack pose;

   @Shadow
   @Final
   private GuiRenderState guiRenderState;

   @Shadow
   @Final
   private ScissorStack scissorStack;

   @Inject(
      method = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V",
      at = @At("HEAD"),
      cancellable = true
   )
   private void aeterna$cachedGuiItem(
      @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int x, int y, int seed, CallbackInfo ci
   ) {
      TrackingItemStackRenderState state = GuiItemCache.getOrResolve(this.minecraft, entity, level, stack, seed);
      if (state != null) {
         this.guiRenderState.addItem(new GuiItemRenderState(new Matrix3x2f(this.pose), state, x, y, this.scissorStack.peek()));
         ci.cancel();
      }
   }
}
