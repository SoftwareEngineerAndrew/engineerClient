package adm.mixin;

import adm.ec.events.GuiEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import adm.features.inventory.InventoryFeature;
import adm.features.itemhelpers.ItemHelpers;
import adm.features.leap.LeapMenu;
import adm.features.party.PartyFeature;
import adm.features.terminals.TermSolver;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerScreen.class)
public class ContainerSlotMixin {
    @Inject(method = "extractSlot", at = @At("TAIL"))
    private void adm$slotOverlays(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        TermSolver.extractSlot(screen, graphics, slot);
        LeapMenu.extractSlot(screen, graphics, slot);
        PartyFeature.extractSlot(screen, graphics, slot);
        ItemHelpers.extractSlot(screen, graphics, slot);
        InventoryFeature.extractSlot(screen, graphics, slot);
        if (PostGuard.wants(GuiEvent.DrawSlot.class)) {
            EventBus.INSTANCE.postAndCatch(new GuiEvent.DrawSlot(screen, graphics, slot));
        }
    }
}
