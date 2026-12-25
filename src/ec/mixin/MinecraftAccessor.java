package com.engineerclient.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface MinecraftAccessor {

    // SS Practice: self-handled click still waits vanilla 4t before hold-repeat
    @Accessor("rightClickDelay")
    void ec$setRightClickDelay(int ticks);
}
