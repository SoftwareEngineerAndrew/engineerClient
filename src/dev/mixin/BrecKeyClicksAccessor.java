package com.devgineerclient.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Better Recorder: key's pending presses; read before the tick consumes them
@Mixin(KeyMapping.class)
public interface BrecKeyClicksAccessor {
    @Accessor("clickCount")
    int brec$clicks();
}
