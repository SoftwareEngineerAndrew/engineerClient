package io.github.aeterna.mixin;

import io.github.aeterna.gui.TooltipCache;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Hovered-slot tooltip cache (TooltipCache): AbstractContainerScreen.extractTooltip rebuilt the tooltip lines (every
// ItemTooltipCallback listener, lore) and their ClientTooltipComponents every frame. Zero-alloc redirects; the build path
// still calls the (virtual) getTooltipFromContainerItem so screen overrides and RETURN injections keep working.
// 26.3 call sites verified with javap in extractTooltip: getTooltipFromContainerItem, ItemStack.getTooltipImage,
// GuiGraphicsExtractor.setTooltipForNextFrame(Font, List, Optional, int, int, Identifier, boolean).
@Mixin(AbstractContainerScreen.class)
abstract class ContainerTooltipCacheMixin {
   @Shadow
   protected abstract List<Component> getTooltipFromContainerItem(ItemStack itemStack);

   @Redirect(
      method = "extractTooltip",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;getTooltipFromContainerItem(Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;"
      )
   )
   private List<Component> aeterna$cachedTooltipLines(AbstractContainerScreen<?> self, ItemStack stack) {
      List<Component> cached = TooltipCache.lookup(self, stack);
      if (cached != null) {
         return cached;
      }
      TooltipCache.beginBuild();
      return TooltipCache.store(self, stack, this.getTooltipFromContainerItem(stack));
   }

   // image only matters when the components are (re)built; skip the per-frame Optional while cached components are reused
   @Redirect(
      method = "extractTooltip",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getTooltipImage()Ljava/util/Optional;")
   )
   private Optional<TooltipComponent> aeterna$cachedTooltipImage(ItemStack stack) {
      return TooltipCache.componentsReady() ? Optional.empty() : stack.getTooltipImage();
   }

   @Redirect(
      method = "extractTooltip",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;setTooltipForNextFrame(Lnet/minecraft/client/gui/Font;Ljava/util/List;Ljava/util/Optional;IILnet/minecraft/resources/Identifier;Z)V"
      )
   )
   private void aeterna$cachedTooltipComponents(
      GuiGraphicsExtractor graphics, Font font, List<Component> texts, Optional<TooltipComponent> image, int x, int y, Identifier style, boolean extraSpace
   ) {
      List<ClientTooltipComponent> components = TooltipCache.components(texts, image);
      if (components == null) {
         graphics.setTooltipForNextFrame(font, texts, image, x, y, style, extraSpace);
         return;
      }
      if (!components.isEmpty()) {
         ((GuiGraphicsTooltipInvoker)graphics).aeterna$setTooltipInternal(font, components, x, y, DefaultTooltipPositioner.INSTANCE, style, false, extraSpace);
      }
   }
}
