package io.github.aeterna.mixin;

import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

// Terrain MDI (TerrainMdiRenderer): native address of a Vulkan MultiDrawBatch's commands (VkMultiDrawIndexedInfoEXT or
// VkDrawIndexedIndirectCommand array, Sodium fills it in prepare()). Read-only; a batch without this interface = old path.
@Pseudo
@Mixin(value = {VKMultiDrawBatch.class, VKIndirectDrawBatch.class}, remap = false)
public interface SodiumBatchCommandsAccessor {
   @Accessor(value = "pCommands", remap = false)
   long aeterna$commands();
}
