package com.engineerclient.mixin;

import adm.ec.features.impl.dungeon.BetterPartyFinder;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

// Better Party Finder: tooltip lines rewritten (built once per hovered stack, TooltipCache). The per-listing fill and texts
// are a SlotPlan provider (BetterPartyFinder.slotPlanProvider), no longer per-slot extractSlot injects.
@Mixin(AbstractContainerScreen.class)
public class PartyFinderMixin {
    @Inject(method = "getTooltipFromContainerItem", at = @At("RETURN"), cancellable = true)
    private void ec$partyFinderTooltip(ItemStack itemStack, CallbackInfoReturnable<List<Component>> cir) {
        List<Component> original = cir.getReturnValue();
        if (original == null) return;
        List<Component> replaced;
        try {
            replaced = BetterPartyFinder.INSTANCE.decorateTooltip((AbstractContainerScreen<?>) (Object) this, itemStack, original);
        } catch (Throwable t) {
            return; // broken tooltip worse than missing line
        }
        if (replaced != null && replaced != original) cir.setReturnValue(replaced);
    }
}
