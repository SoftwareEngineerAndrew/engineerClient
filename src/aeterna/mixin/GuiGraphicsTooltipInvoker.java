package io.github.aeterna.mixin;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// Tooltip cache: hands cached ClientTooltipComponents to vanilla's deferred-tooltip setter. 26.3 signature verified with
// javap: private void setTooltipForNextFrameInternal(Font, List<ClientTooltipComponent>, int, int, ClientTooltipPositioner,
// Identifier, boolean, boolean).
@Mixin(GuiGraphicsExtractor.class)
public interface GuiGraphicsTooltipInvoker {
   @Invoker("setTooltipForNextFrameInternal")
   void aeterna$setTooltipInternal(
      Font font,
      List<ClientTooltipComponent> lines,
      int xo,
      int yo,
      ClientTooltipPositioner positioner,
      @Nullable Identifier style,
      boolean replaceExisting,
      boolean extraSpaceAfterFirstLine
   );
}
