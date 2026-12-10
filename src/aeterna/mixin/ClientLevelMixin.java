package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.Aeterna;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.timeline.Timeline;
import net.minecraft.util.RandomSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
   // Block breaking progress starts/changes/ends: a crumbling block entity must go through vanilla extraction (BlockEntityFilter).
   @Inject(method = "destroyBlockProgress", at = @At("HEAD"))
   private void aeterna$onDestroyProgress(int id, BlockPos pos, int progress, CallbackInfo ci) {
      io.github.aeterna.residency.BlockEntityFilter.bump(io.github.aeterna.residency.BlockEntityFilter.BUMP_DESTROY);
   }

   @Inject(method = "removeProgress", at = @At("HEAD"))
   private void aeterna$onRemoveProgress(net.minecraft.server.level.BlockDestructionProgress progress, CallbackInfo ci) {
      io.github.aeterna.residency.BlockEntityFilter.bump(io.github.aeterna.residency.BlockEntityFilter.BUMP_DESTROY);
   }

   @Unique
   private static final boolean AETERNA$POLYDIUM_LOADED = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("polydium");

   @Unique
   private final RandomSource aeterna$animRandom = new net.minecraft.world.level.levelgen.SingleThreadedRandomSource(0L);

   @Unique
   private static final Predicate<Holder<Biome>> AETERNA$HAS_AMBIENT_PARTICLES = SpatialVisibilityCache::hasBiomeAmbientParticles;

   @Unique
   private @Nullable BlockState aeterna$lastAnimateState;

   @Unique
   private long aeterna$lastAnimatePosLong;

   @Unique
   private boolean aeterna$lastAnimateCulled;

   @Unique
   private final long[] aeterna$animChunkKeys = new long[64];

   @Unique
   private final LevelChunk[] aeterna$animChunks = new LevelChunk[64];

   @Unique
   private final boolean[] aeterna$animChunkHasAmbient = new boolean[64];

   @Unique
   private final boolean[] aeterna$rawAmbientGrid = new boolean[49];

   @Unique
   private boolean aeterna$lastAnimateHasAmbient = true;

   @Unique
   private boolean aeterna$inAnimateTick;

   @Unique
   private boolean aeterna$skipAmbientParticles;

   @Unique
   private boolean aeterna$dimChecked;

   @Unique
   private boolean aeterna$dimHasAmbientParticles;

   @Unique
   private int aeterna$lastBiomePcx = Integer.MIN_VALUE;

   @Unique
   private int aeterna$lastBiomePcz = Integer.MIN_VALUE;

   @Unique
   private int aeterna$biomeCheckCounter = 0;

   @Unique
   private boolean aeterna$biomeDirty = true;

   @WrapOperation(
      method = "animateTick",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/util/RandomSource;createThreadLocalInstance()Lnet/minecraft/util/RandomSource;"
      )
   )
   private RandomSource aeterna$fastAnimateRandom(Operation<RandomSource> original) {
      return Aeterna.enabled ? this.aeterna$animRandom : original.call();
   }

   @Inject(method = "animateTick", at = @At("HEAD"))
   private void aeterna$beginAnimateTick(int x, int y, int z, CallbackInfo ci) {
      Arrays.fill(this.aeterna$animChunkKeys, Long.MIN_VALUE);
      this.aeterna$inAnimateTick = true;
      this.aeterna$lastAnimateCulled = false;
      this.aeterna$lastAnimateHasAmbient = true;
      if (!Aeterna.enabled) {
         this.aeterna$skipAmbientParticles = false;
         Arrays.fill(this.aeterna$animChunkHasAmbient, true);
         return;
      }
      ClientLevel self = (ClientLevel) (Object) this;
      if (!this.aeterna$dimChecked) {
         this.aeterna$dimChecked = true;
         boolean dimHas = self.dimensionType().attributes().keySet().contains(EnvironmentAttributes.AMBIENT_PARTICLES);
         if (!dimHas) {
            for (Holder<Timeline> tl : self.dimensionType().timelines()) {
               if (tl.isBound() && tl.value().attributes().contains(EnvironmentAttributes.AMBIENT_PARTICLES)) {
                  dimHas = true;
                  break;
               }
            }
         }
         this.aeterna$dimHasAmbientParticles = dimHas;
      }
      int pcx = x >> 4;
      int pcz = z >> 4;
      var source = self.getChunkSource();
      boolean rescanBiomes = !this.aeterna$dimHasAmbientParticles
         && (this.aeterna$biomeDirty
            || pcx != this.aeterna$lastBiomePcx
            || pcz != this.aeterna$lastBiomePcz
            || (++this.aeterna$biomeCheckCounter >= 20));
      if (rescanBiomes) {
         this.aeterna$biomeDirty = false;
         this.aeterna$lastBiomePcx = pcx;
         this.aeterna$lastBiomePcz = pcz;
         this.aeterna$biomeCheckCounter = 0;
         boolean anyChunkHasAmbient = false;
         for (int dx = -3; dx <= 3; dx++) {
            int cx = pcx + dx;
            for (int dz = -3; dz <= 3; dz++) {
               int cz = pcz + dz;
               LevelChunk chunk = source.getChunk(cx, cz, ChunkStatus.FULL, false);
               if (dx >= -2 && dx <= 2 && dz >= -2 && dz <= 2) {
                  int slot = ((cx & 7) << 3) | (cz & 7);
                  this.aeterna$animChunkKeys[slot] = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                  this.aeterna$animChunks[slot] = chunk;
               }
               boolean chunkHasAmbient = false;
               if (chunk != null) {
                  for (LevelChunkSection section : chunk.getSections()) {
                     if (section != null && section.getBiomes().maybeHas(AETERNA$HAS_AMBIENT_PARTICLES)) {
                        chunkHasAmbient = true;
                        anyChunkHasAmbient = true;
                        break;
                     }
                  }
               }
               this.aeterna$rawAmbientGrid[(dx + 3) * 7 + (dz + 3)] = chunkHasAmbient;
            }
         }
         Arrays.fill(this.aeterna$animChunkHasAmbient, true);
         for (int dx = -2; dx <= 2; dx++) {
            int cx = pcx + dx;
            for (int dz = -2; dz <= 2; dz++) {
               int cz = pcz + dz;
               int slot = ((cx & 7) << 3) | (cz & 7);
               this.aeterna$animChunkHasAmbient[slot] = SpatialVisibilityCache.hasAmbientInNeighborhood(this.aeterna$rawAmbientGrid, dx, dz);
            }
         }
         this.aeterna$skipAmbientParticles = !anyChunkHasAmbient;
      } else {
         if (this.aeterna$dimHasAmbientParticles) {
            this.aeterna$skipAmbientParticles = false;
            Arrays.fill(this.aeterna$animChunkHasAmbient, true);
         }
         boolean cullRooms = com.engineerclient.culling.ParticleCulling.spawnCullActive
            && com.engineerclient.culling.CullState.visibleTiles != 0L
            && com.engineerclient.culling.CullState.viewMask != null;
         for (int dx = -2; dx <= 2; dx++) {
            int cx = pcx + dx;
            for (int dz = -2; dz <= 2; dz++) {
               int cz = pcz + dz;
               if (cullRooms && !com.engineerclient.culling.CullState.viewMask.keeps(cx, cz)) {
                  continue;
               }
               int slot = ((cx & 7) << 3) | (cz & 7);
               this.aeterna$animChunkKeys[slot] = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
               this.aeterna$animChunks[slot] = source.getChunk(cx, cz, ChunkStatus.FULL, false);
            }
         }
      }
   }

   @Inject(method = "animateTick", at = @At("RETURN"))
   private void aeterna$endAnimateTick(int x, int y, int z, CallbackInfo ci) {
      Arrays.fill(this.aeterna$animChunks, null);
      this.aeterna$inAnimateTick = false;
      this.aeterna$lastAnimateCulled = false;
   }

   @WrapWithCondition(method = "sendBlockUpdated", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;blockChanged(Lnet/minecraft/core/BlockPos;I)V"))
   private boolean aeterna$swapBlockChanged(net.minecraft.client.renderer.extract.LevelExtractor extractor, BlockPos pos, int flags) {
      return io.github.aeterna.LevelSwapCoalescer.keepDirty();
   }

   @WrapWithCondition(method = "setBlocksDirty", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;setBlockDirty(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V"))
   private boolean aeterna$swapBlockDirty(net.minecraft.client.renderer.extract.LevelExtractor extractor, BlockPos pos, BlockState old, BlockState now) {
      return io.github.aeterna.LevelSwapCoalescer.keepDirty();
   }

   @WrapWithCondition(method = "setSectionDirtyWithNeighbors", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;setSectionDirtyWithNeighbors(III)V"))
   private boolean aeterna$swapSectionDirty(net.minecraft.client.renderer.extract.LevelExtractor extractor, int x, int y, int z) {
      return io.github.aeterna.LevelSwapCoalescer.keepDirty();
   }

   @WrapWithCondition(method = "setSectionRangeDirty", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;setSectionRangeDirty(IIIIII)V"))
   private boolean aeterna$swapRangeDirty(net.minecraft.client.renderer.extract.LevelExtractor extractor, int x0, int y0, int z0, int x1, int y1, int z1) {
      return io.github.aeterna.LevelSwapCoalescer.keepDirty();
   }

   // these run inside packet handlers: a throw would disconnect, so failures are caught and fall back to a full visibility reset
   @Inject(method = "unload(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("HEAD"))
   private void aeterna$onUnloadChunk(LevelChunk chunk, CallbackInfo ci) {
      this.aeterna$biomeDirty = true;
      try {
         GpuRegionBatchManager.unloadChunk(chunk.getPos().x(), chunk.getPos().z());
      } catch (Throwable t) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.LEVEL_CHUNK_UNLOAD, t);
      }
   }

   @Inject(method = "sendBlockUpdated", at = @At("HEAD"))
   private void aeterna$onBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
      try {
         boolean oldSolid = oldState.isSolidRender();
         boolean newSolid = newState.isSolidRender();
         if ((oldState.canOcclude() && oldSolid) != (newState.canOcclude() && newSolid)) {
            SpatialVisibilityCache.noteBlockGeometryChange();
         }
         com.engineerclient.culling.DungeonCullEngine.onBlockChanged(pos.getX(), pos.getY(), pos.getZ(), oldSolid, newSolid);
      } catch (Throwable t) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.LEVEL_BLOCK_UPDATED, t);
         io.github.aeterna.HookGuard.run(io.github.aeterna.HookGuard.FALLBACK_INVALIDATE, SpatialVisibilityCache::reset);
      }
   }

   @Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"))
   private void aeterna$onSectionDirty(int sectionX, int sectionY, int sectionZ, CallbackInfo ci) {
      try {
         if (!GpuRegionBatchManager.cells().isEmpty()) {
            SpatialVisibilityCache.invalidateSection(sectionX, sectionY, sectionZ);
         }
      } catch (Throwable t) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.LEVEL_SECTION_DIRTY, t);
         io.github.aeterna.HookGuard.run(io.github.aeterna.HookGuard.FALLBACK_INVALIDATE, SpatialVisibilityCache::reset);
      }
   }

   @Inject(method = "setSectionRangeDirty", at = @At("HEAD"))
   private void aeterna$onRangeDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
      try {
         aeterna$invalidateRange(minX, minY, minZ, maxX, maxY, maxZ);
      } catch (Throwable t) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.LEVEL_SECTION_DIRTY, t);
         io.github.aeterna.HookGuard.run(io.github.aeterna.HookGuard.FALLBACK_INVALIDATE, SpatialVisibilityCache::reset);
      }
   }

   @Unique
   private static void aeterna$invalidateRange(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
      SpatialVisibilityCache.noteBlockGeometryChange();
      if (GpuRegionBatchManager.cells().isEmpty()) {
         return;
      }
      for (int y = minY; y <= maxY; y++) {
         for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
               SpatialVisibilityCache.invalidateSection(x, y, z);
            }
         }
      }
   }

   @WrapOperation(
      method = "doAnimateTick",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"
      )
   )
   private BlockState aeterna$fastAnimateBlockState(ClientLevel self, BlockPos pos, Operation<BlockState> original) {
      this.aeterna$lastAnimateCulled = false;
      if (!Aeterna.enabled) {
         this.aeterna$lastAnimateState = null;
         return original.call(self, pos);
      }
      int x = pos.getX();
      int y = pos.getY();
      int z = pos.getZ();
      if (com.engineerclient.culling.ParticleCulling.cullsAmbient(x, y, z)) {
         BlockState air = Blocks.AIR.defaultBlockState();
         this.aeterna$lastAnimateState = air;
         this.aeterna$lastAnimatePosLong = pos.asLong();
         this.aeterna$lastAnimateCulled = true;
         return air;
      }
      int cx = x >> 4;
      int cz = z >> 4;
      LevelChunk chunk;
      if (this.aeterna$inAnimateTick) {
         int slot = ((cx & 7) << 3) | (cz & 7);
         long key = ((long)cx << 32) | (cz & 0xFFFFFFFFL);
         if (this.aeterna$animChunkKeys[slot] == key) {
            chunk = this.aeterna$animChunks[slot];
            this.aeterna$lastAnimateHasAmbient = this.aeterna$dimHasAmbientParticles || this.aeterna$animChunkHasAmbient[slot];
         } else {
            chunk = self.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
            this.aeterna$animChunkKeys[slot] = key;
            this.aeterna$animChunks[slot] = chunk;
            this.aeterna$animChunkHasAmbient[slot] = true;
            this.aeterna$lastAnimateHasAmbient = true;
         }
      } else {
         chunk = self.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
         this.aeterna$lastAnimateHasAmbient = true;
      }
      BlockState state;
      if (chunk == null || y < self.getMinY() || y >= self.getMaxY()) {
         state = Blocks.AIR.defaultBlockState();
      } else {
         int secIdx = self.getSectionIndex(y);
         LevelChunkSection[] sections = chunk.getSections();
         if (secIdx < 0 || secIdx >= sections.length || sections[secIdx] == null || sections[secIdx].hasOnlyAir()) {
            state = Blocks.AIR.defaultBlockState();
         } else {
            state = sections[secIdx].getBlockState(x & 15, y & 15, z & 15);
         }
      }
      this.aeterna$lastAnimateState = state;
      this.aeterna$lastAnimatePosLong = pos.asLong();
      return state;
   }

   @Inject(
      method = "doAnimateTick",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/world/level/block/state/BlockState;getBlock()Lnet/minecraft/world/level/block/Block;",
         ordinal = 0
      ),
      cancellable = true
   )
   private void aeterna$skipAirAnimateTick(
      int x,
      int y,
      int z,
      int radius,
      RandomSource random,
      @Nullable Block markerBlock,
      BlockPos.MutableBlockPos pos,
      CallbackInfo ci
   ) {
      if (Aeterna.enabled
         && markerBlock == null
         && this.aeterna$lastAnimateState != null
         && this.aeterna$lastAnimateState.isAir()
         && (this.aeterna$lastAnimateCulled || this.aeterna$skipAmbientParticles || !this.aeterna$lastAnimateHasAmbient)) {
         ci.cancel();
      }
   }

   @WrapOperation(
      method = "doAnimateTick",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/multiplayer/ClientLevel;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"
      )
   )
   private FluidState aeterna$fastAnimateFluidState(ClientLevel self, BlockPos pos, Operation<FluidState> original) {
      if (!AETERNA$POLYDIUM_LOADED && Aeterna.enabled && this.aeterna$lastAnimateState != null && pos.asLong() == this.aeterna$lastAnimatePosLong) {
         return this.aeterna$lastAnimateState.getFluidState();
      }
      return original.call(self, pos);
   }

   @WrapOperation(
      method = "doAnimateTick",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"
      )
   )
   private Object aeterna$fastAnimateAmbientParticles(
      EnvironmentAttributeSystem system, EnvironmentAttribute<?> attribute, BlockPos pos, Operation<Object> original
   ) {
      if (Aeterna.enabled
         && attribute == EnvironmentAttributes.AMBIENT_PARTICLES
         && (this.aeterna$lastAnimateCulled || this.aeterna$skipAmbientParticles || !this.aeterna$lastAnimateHasAmbient)) {
         return Collections.emptyList();
      }
      return original.call(system, attribute, pos);
   }

   @ModifyVariable(method = "setServerVerifiedBlockState", at = @At("HEAD"), argsOnly = true)
   private int aeterna$prioritizeNearbyServerBlockUpdates(int flags, BlockPos pos, BlockState state) {
      if (!Aeterna.enabled || !Aeterna.immediateServerBlockUpdates || (flags & 8) != 0) {
         return flags;
      }
      Player player = Minecraft.getInstance().player;
      if (player == null) {
         return flags;
      }
      double r = Aeterna.serverBlockUpdateRadius;
      double r2 = r * r;
      boolean promote;
      if (pos.distToCenterSqr(player.getX(), player.getY(), player.getZ()) <= r2) {
         com.engineerclient.performance.ServerBlockPromotion.promotedPlayer++;
         promote = true;
      } else {
         Vec3 zpewCam = com.engineerclient.misc.Zpew.cameraPos();
         promote = zpewCam != null && pos.distToCenterSqr(zpewCam.x, zpewCam.y, zpewCam.z) <= r2;
         if (promote) {
            com.engineerclient.performance.ServerBlockPromotion.promotedZpew++;
         }
      }
      // measured against the rule that decides (Sodium's): observation only, the flags below are unchanged
      com.engineerclient.performance.ServerBlockPromotion.note(pos, promote);
      return promote ? flags | 8 : flags;
   }
}
