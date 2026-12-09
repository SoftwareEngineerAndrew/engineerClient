package com.engineerclient.mixin;

import com.engineerclient.gui.SlotPlan;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
public class SearchBarSlotMixin {
    // after vanilla's slot body; SlotPlan.beginSlot runs afterBody itself when a plan hides the body
    @Inject(method = "extractSlot", at = @At("TAIL"))
    private void ec$shadeMiss(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        SlotPlan.afterBody(graphics, slot);
    }
}
