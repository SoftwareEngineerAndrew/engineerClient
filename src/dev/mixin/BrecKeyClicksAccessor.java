package com.devgineerclient.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Read before the tick takes them.
@Mixin(KeyMapping.class)
public interface BrecKeyClicksAccessor {
    @Accessor("clickCount")
    int brec$clicks();
}
