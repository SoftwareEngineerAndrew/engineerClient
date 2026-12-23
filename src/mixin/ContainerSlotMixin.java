package adm.mixin;

import adm.features.clutter.Clutter;
import adm.features.inventory.InventoryFeature;
import adm.features.itemhelpers.ItemHelpers;
import adm.features.leap.LeapMenu;
import adm.features.party.PartyFeature;
import adm.features.terminals.TermSolver;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
public class ContainerSlotMixin {
    @Shadow protected Slot hoveredSlot;

    @ModifyExpressionValue(
        method = {"extractSlotHighlightBack", "extractSlotHighlightFront"},
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;isHighlightable()Z")
    )
    private boolean adm$noPaneHighlight(boolean highlightable) {
        return highlightable && Clutter.highlightsSlot(hoveredSlot);
    }

    @ModifyExpressionValue(
        method = "extractSlot",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;getNoItemIcon()Lnet/minecraft/resources/Identifier;")
    )
    private Identifier adm$noOffhandIcon(Identifier icon) {
        return Clutter.emptySlotIcon(icon);
    }

    @Inject(method = "extractSlot", at = @At("TAIL"))
    private void adm$slotOverlays(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        TermSolver.extractSlot(screen, graphics, slot);
        LeapMenu.extractSlot(screen, graphics, slot);
        PartyFeature.extractSlot(screen, graphics, slot);
        ItemHelpers.extractSlot(screen, graphics, slot);
        InventoryFeature.extractSlot(screen, graphics, slot);
    }
}
