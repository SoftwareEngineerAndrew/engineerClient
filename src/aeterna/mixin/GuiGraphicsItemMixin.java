package io.github.aeterna.mixin;
import io.github.aeterna.gui.*; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.*; import net.minecraft.client.gui.GuiGraphicsExtractor.ScissorStack; import net.minecraft.client.renderer.item.TrackingItemStackRenderState; import net.minecraft.client.renderer.state.gui.*; import net.minecraft.util.FormattedCharSequence; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.Level; import org.joml.*; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiGraphicsExtractor.class)
abstract class GuiGraphicsItemMixin {
   @Shadow @Final private Minecraft minecraft;
   @Shadow @Final private Matrix3x2fStack pose;
   @Shadow @Final private GuiRenderState guiRenderState;
   @Shadow @Final private ScissorStack scissorStack;
   @Shadow public abstract void text(Font font, FormattedCharSequence text, int x, int y, int color, boolean dropShadow);

   @Inject(method = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V", at = @At("HEAD"), cancellable = true)
   private void aeterna$cachedGuiItem(@Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int x, int y, int seed, CallbackInfo ci) {
      TrackingItemStackRenderState state = GuiItemCache.getOrResolve(this.minecraft, entity, level, stack, seed);
      if (state != null) {
         this.guiRenderState.addItem(new GuiItemRenderState(new Matrix3x2f(this.pose), state, x, y, this.scissorStack.peek()));
         ci.cancel();
      }
   }

   @Inject(method = "text(Lnet/minecraft/client/gui/Font;Ljava/lang/String;IIIZ)V", at = @At("HEAD"), cancellable = true)
   private void aeterna$useCachedStringOrder(Font font, @Nullable String text, int x, int y, int color, boolean dropShadow, CallbackInfo ci) {
      if (text == null) return;
      FormattedCharSequence cached = GuiTextCache.getOrShapeString(text);
      if (cached != null) { this.text(font, cached, x, y, color, dropShadow); ci.cancel(); }
   }
}
