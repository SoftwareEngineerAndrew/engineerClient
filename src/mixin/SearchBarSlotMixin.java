package com.engineerclient.mixin;

import com.engineerclient.gui.SlotPlan;
import com.engineerclient.skyblock.SearchBar;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
public class SearchBarSlotMixin {
    // after vanilla's slot body: planned front decorations (Item Protection outline / locked-slot shade), then search shading
    @Inject(method = "extractSlot", at = @At("TAIL"))
    private void ec$shadeMiss(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        SlotPlan.endSlot(graphics, slot);
        SearchBar.INSTANCE.shadeSlot(graphics, slot);
    }
}
