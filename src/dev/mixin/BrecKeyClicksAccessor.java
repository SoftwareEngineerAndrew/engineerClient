package com.devgineerclient.mixin;
import net.minecraft.client.KeyMapping; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(KeyMapping.class)
public interface BrecKeyClicksAccessor {
@Accessor("clickCount") int brec$clicks(); }
