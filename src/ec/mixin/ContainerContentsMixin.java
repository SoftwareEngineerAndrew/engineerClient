package com.engineerclient.mixin;

import adm.ec.events.ContainerContentsEvent;
import adm.ec.events.SetSlotEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(AbstractContainerMenu.class)
public class ContainerContentsMixin {
    @Inject(method = "initializeContents", at = @At("TAIL"))
    private void ec$contents(int stateId, List<ItemStack> items, ItemStack carried, CallbackInfo ci) {
        if (PostGuard.wants(ContainerContentsEvent.class)) {
            EventBus.INSTANCE.postAndCatch(new ContainerContentsEvent((AbstractContainerMenu) (Object) this));
        }
    }

    @Inject(method = "setItem(IILnet/minecraft/world/item/ItemStack;)V", at = @At("TAIL"))
    private void ec$setItem(int slot, int stateId, ItemStack stack, CallbackInfo ci) {
        if (PostGuard.wants(SetSlotEvent.class)) {
            AbstractContainerMenu self = (AbstractContainerMenu) (Object) this;
            EventBus.INSTANCE.postAndCatch(new SetSlotEvent(self.containerId, slot, stack, self, self.slots));
        }
    }
}
