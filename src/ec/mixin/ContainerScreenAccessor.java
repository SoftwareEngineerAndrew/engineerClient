package com.engineerclient.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Window pos/size (GUI px) for ADR: slots + mouse recorded relative to top-left so viewer can redraw.
@Mixin(AbstractContainerScreen.class)
public interface ContainerScreenAccessor {

    @Accessor("leftPos")
    int adrLeftPos();

    @Accessor("topPos")
    int adrTopPos();

    @Accessor("imageWidth")
    int adrImageWidth();

    @Accessor("imageHeight")
    int adrImageHeight();

    @Accessor("lastQuickMoved")
    void setLastQuickMoved(ItemStack stack);

    @Accessor("hoveredSlot")
    net.minecraft.world.inventory.Slot ecHoveredSlot();
}
