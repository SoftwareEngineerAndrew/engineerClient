package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.RenderSectionCoordAccess;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSection", remap = false)
public abstract class RenderSectionCoordMixin implements RenderSectionCoordAccess {
    @Shadow(remap = false) public abstract int getChunkX();
    @Shadow(remap = false) public abstract int getChunkZ();
    @Shadow(remap = false) @Final private List<?> runningJobs;

    @Override
    public int ec$chunkX() {
        return this.getChunkX();
    }

    @Override
    public int ec$chunkZ() {
        return this.getChunkZ();
    }

    @Override
    public boolean ec$hasRunningJobs() {
        return !this.runningJobs.isEmpty();
    }
}
