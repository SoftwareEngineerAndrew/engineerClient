package com.engineerclient.mixin;

import com.engineerclient.p3sim.Arena;
import com.engineerclient.p3sim.SimServer;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

// P3 Sim: void flat generator builds F7 arena into each new chunk (Arena.fill), only while SimServer.getServer() runs; other flat worlds untouched.
@Mixin(FlatLevelSource.class)
public class P3SimWorldMixin {

    // 26.3 renamed fillFromNoise -> buildTerrain (chunk first, + biome inputs).
    @Inject(method = "buildTerrain", at = @At("HEAD"))
    private void ec$arena(ChunkAccess chunk, Blender blender, RandomState random, StructureManager structures, BiomeManager biomes,
                          WorldGenRegion region, Set<Holder<Biome>> possibleBiomes, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (SimServer.INSTANCE.getServer() != null) Arena.INSTANCE.fill(chunk);
    }
}
