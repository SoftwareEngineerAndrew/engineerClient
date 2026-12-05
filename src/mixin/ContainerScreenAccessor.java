package com.engineerclient.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// ADR records slots and the mouse relative to the window's top-left so the viewer can redraw it.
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
}
