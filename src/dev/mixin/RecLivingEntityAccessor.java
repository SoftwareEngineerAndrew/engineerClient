package com.devgineerclient.mixin;
import net.minecraft.world.entity.LivingEntity; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(LivingEntity.class)
public interface RecLivingEntityAccessor {
@Accessor("swingState") LivingEntity.SwingState dc$recSwingState(); }
