package com.engineerclient.mixin;

import adm.ec.events.GuiEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import adm.ec.features.dungeon.LeapMenu;
import com.engineerclient.gui.SlotPlan;
import com.engineerclient.terminals.TermSolver;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractContainerScreen.class)
public class TerminalGuiMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void ec$termRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        SlotPlan.beginFrame(screen);
        if (TermSolver.renderCustomGui(screen, graphics, mouseX, mouseY)
                || LeapMenu.renderOverlay(screen, graphics, mouseX, mouseY)) {
            ci.cancel();
        }
    }

    // AbstractRecipeBookScreen (InventoryScreen, CraftingScreen, etc.) overrides extractRenderState and calls
    // super.extractContents without calling super.extractRenderState, so SlotPlan.beginFrame must also run here.
    @Inject(method = "extractContents", at = @At("HEAD"))
    private void ec$slotPlanBeginContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        SlotPlan.beginFrame((AbstractContainerScreen<?>) (Object) this);
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void ec$termMouseClicked(MouseButtonEvent event, boolean doubleClick, CallbackInfoReturnable<Boolean> cir) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        if (TermSolver.handleCustomClick(screen, event.x(), event.y(), event.button())
                || LeapMenu.handleMouseClick(screen, event.x(), event.y(), event.button())) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void ec$leapKeyPressed(KeyEvent event, CallbackInfoReturnable<Boolean> cir) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        if (LeapMenu.handleKeyPress(screen, event.key())) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "extractSlot", at = @At("HEAD"), cancellable = true)
    private void ec$termExtractSlot(GuiGraphicsExtractor graphics, Slot slot, int mouseX, int mouseY, CallbackInfo ci) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        if (SlotPlan.beginSlot(screen, graphics, slot)) {
            ci.cancel();
        }
    }

    @Inject(method = "extractTooltip", at = @At("HEAD"), cancellable = true)
    private void ec$termExtractTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY, CallbackInfo ci) {
        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        if (TermSolver.isTerminalOpen()
                || LeapMenu.isLeapOverlayActive(screen)
                || (PostGuard.wants(GuiEvent.DrawTooltip.class)
                && EventBus.INSTANCE.postAndCatch(new GuiEvent.DrawTooltip(screen, graphics, mouseX, mouseY)))) {
            ci.cancel();
        }
    }
}
