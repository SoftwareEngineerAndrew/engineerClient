package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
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
import org.spongepowered.asm.mixin.injection.At;

// Hovered-slot tooltip cache (TooltipCache): AbstractContainerScreen.extractTooltip rebuilt the tooltip lines (every
// ItemTooltipCallback listener, lore) and their ClientTooltipComponents every frame. Wraps chain with other mods' hooks;
// Operation.call (varargs) only runs on a miss.
// 26.3 call sites verified with javap in extractTooltip: getTooltipFromContainerItem, ItemStack.getTooltipImage (once each),
// GuiGraphicsExtractor.setTooltipForNextFrame(Font, List, Optional, int, int, Identifier, boolean).
@Mixin(AbstractContainerScreen.class)
abstract class ContainerTooltipCacheMixin {
   @WrapOperation(
      method = "extractTooltip",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;getTooltipFromContainerItem(Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;"
      )
   )
   private List<Component> aeterna$cachedTooltipLines(AbstractContainerScreen<?> self, ItemStack stack, Operation<List<Component>> original) {
      List<Component> cached = TooltipCache.lookup(self, stack);
      if (cached != null) {
         return cached;
      }
      TooltipCache.beginBuild();
      return TooltipCache.store(self, stack, original.call(self, stack));
   }

   // image only matters when the components are (re)built; skip the per-frame Optional while cached components are reused
   @WrapOperation(
      method = "extractTooltip",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getTooltipImage()Ljava/util/Optional;")
   )
   private Optional<TooltipComponent> aeterna$cachedTooltipImage(ItemStack stack, Operation<Optional<TooltipComponent>> original) {
      return TooltipCache.componentsReady() ? Optional.empty() : original.call(stack);
   }

   // zero-alloc: cached components go straight to the internal setter and the vanilla call is skipped
   @WrapWithCondition(
      method = "extractTooltip",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;setTooltipForNextFrame(Lnet/minecraft/client/gui/Font;Ljava/util/List;Ljava/util/Optional;IILnet/minecraft/resources/Identifier;Z)V"
      )
   )
   private boolean aeterna$cachedTooltipComponents(
      GuiGraphicsExtractor graphics, Font font, List<Component> texts, Optional<TooltipComponent> image, int x, int y, Identifier style, boolean extraSpace
   ) {
      List<ClientTooltipComponent> components = TooltipCache.components(texts, image);
      if (components == null) {
         return true;
      }
      if (!components.isEmpty()) {
         ((GuiGraphicsTooltipInvoker)graphics).aeterna$setTooltipInternal(font, components, x, y, DefaultTooltipPositioner.INSTANCE, style, false, extraSpace);
      }
      return false;
   }
}
