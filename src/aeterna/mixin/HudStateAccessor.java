package io.github.aeterna.mixin;

import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Hud.class)
public interface HudStateAccessor {
   @Accessor("tickCount")
   int aeterna$tickCount();

   @Accessor("overlayMessageString")
   @Nullable Component aeterna$overlayMessageString();

   @Accessor("overlayMessageTime")
   int aeterna$overlayMessageTime();

   @Accessor("toolHighlightTimer")
   int aeterna$toolHighlightTimer();

   @Accessor("lastToolHighlight")
   ItemStack aeterna$lastToolHighlight();

   // ItemNamePopup (L04): vanilla's tick step applied at the HUD frame start
   @Accessor("toolHighlightTimer")
   void aeterna$setToolHighlightTimer(int timer);

   @Accessor("lastToolHighlight")
   void aeterna$setLastToolHighlight(ItemStack stack);

   @Accessor("titleTime")
   int aeterna$titleTime();

   @Accessor("titleFadeInTime")
   int aeterna$titleFadeInTime();

   @Accessor("titleStayTime")
   int aeterna$titleStayTime();

   @Accessor("titleFadeOutTime")
   int aeterna$titleFadeOutTime();

   @Accessor("title")
   @Nullable Component aeterna$title();

   @Accessor("subtitle")
   @Nullable Component aeterna$subtitle();

   @Accessor("healthBlinkTime")
   long aeterna$healthBlinkTime();

   @Accessor("displayHealth")
   int aeterna$displayHealth();

   @Accessor("lastHealthTime")
   long aeterna$lastHealthTime();

   @Accessor("animateOverlayMessageColor")
   boolean aeterna$animateOverlayMessageColor();
}
