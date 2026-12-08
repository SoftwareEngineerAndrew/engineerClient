package io.github.aeterna.mixin;
import com.engineerclient.culling.*; import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.Aeterna; import io.github.aeterna.culling.SpatialVisibilityCache; import io.github.aeterna.gpu.GpuRegionBatchManager; import java.util.*; import java.util.function.Predicate; import net.minecraft.client.Minecraft; import net.minecraft.client.multiplayer.ClientLevel; import net.minecraft.core.*; import net.minecraft.util.RandomSource; import net.minecraft.world.attribute.*; import net.minecraft.world.entity.player.Player; import net.minecraft.world.level.biome.Biome; import net.minecraft.world.level.block.*; import net.minecraft.world.level.block.state.BlockState; import net.minecraft.world.level.chunk.*; import net.minecraft.world.level.chunk.status.ChunkStatus; import net.minecraft.world.level.material.FluidState; import net.minecraft.world.phys.Vec3; import net.minecraft.world.timeline.Timeline; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
   @Unique private static final boolean AETERNA$POLYDIUM_LOADED = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("polydium");
   @Unique private final RandomSource aeterna$animRandom = new net.minecraft.world.level.levelgen.SingleThreadedRandomSource(0L);
   @Unique private static final Predicate<Holder<Biome>> AETERNA$HAS_AMBIENT_PARTICLES = SpatialVisibilityCache::hasBiomeAmbientParticles;
   @Unique private @Nullable BlockState aeterna$lastAnimateState;
   @Unique private long aeterna$lastAnimatePosLong;
   @Unique private boolean aeterna$lastAnimateCulled, aeterna$inAnimateTick, aeterna$skipAmbientParticles, aeterna$dimChecked, aeterna$dimHasAmbientParticles, aeterna$lastAnimateHasAmbient = true, aeterna$biomeDirty = true;
   @Unique private final long[] aeterna$animChunkKeys = new long[64];
   @Unique private final LevelChunk[] aeterna$animChunks = new LevelChunk[64];
   @Unique private final boolean[] aeterna$animChunkHasAmbient = new boolean[64], aeterna$rawAmbientGrid = new boolean[49];
   @Unique private int aeterna$lastBiomePcx = Integer.MIN_VALUE, aeterna$lastBiomePcz = Integer.MIN_VALUE, aeterna$biomeCheckCounter = 0;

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
      this.aeterna$inAnimateTick = true; this.aeterna$lastAnimateCulled = false; this.aeterna$lastAnimateHasAmbient = true;
      if (!Aeterna.enabled) { this.aeterna$skipAmbientParticles = false; Arrays.fill(this.aeterna$animChunkHasAmbient, true); return; }
      ClientLevel self = (ClientLevel)(Object)this;
      if (!this.aeterna$dimChecked) {
         this.aeterna$dimChecked = true;
         boolean dimHas = self.dimensionType().attributes().keySet().contains(EnvironmentAttributes.AMBIENT_PARTICLES);
         if (!dimHas) for (Holder<Timeline> tl : self.dimensionType().timelines()) if (tl.isBound() && tl.value().attributes().contains(EnvironmentAttributes.AMBIENT_PARTICLES)) { dimHas = true; break; }
         this.aeterna$dimHasAmbientParticles = dimHas;
      }
      int pcx = x >> 4, pcz = z >> 4;
      var source = self.getChunkSource();
      if (!this.aeterna$dimHasAmbientParticles && (this.aeterna$biomeDirty || pcx != this.aeterna$lastBiomePcx || pcz != this.aeterna$lastBiomePcz || ++this.aeterna$biomeCheckCounter >= 20)) {
         this.aeterna$biomeDirty = false; this.aeterna$lastBiomePcx = pcx; this.aeterna$lastBiomePcz = pcz; this.aeterna$biomeCheckCounter = 0;
         boolean any = false;
         for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            int cx = pcx + dx, cz = pcz + dz;
            LevelChunk chunk = source.getChunk(cx, cz, ChunkStatus.FULL, false);
            if (dx >= -2 && dx <= 2 && dz >= -2 && dz <= 2) {
               int slot = ((cx & 7) << 3) | (cz & 7);
               this.aeterna$animChunkKeys[slot] = ((long)cx << 32) | (cz & 0xFFFFFFFFL); this.aeterna$animChunks[slot] = chunk;
            }
            boolean has = false;
            if (chunk != null) for (LevelChunkSection sec : chunk.getSections()) if (sec != null && sec.getBiomes().maybeHas(AETERNA$HAS_AMBIENT_PARTICLES)) { has = true; any = true; break; }
            this.aeterna$rawAmbientGrid[(dx + 3) * 7 + (dz + 3)] = has;
         }
         Arrays.fill(this.aeterna$animChunkHasAmbient, true);
         for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++)
            this.aeterna$animChunkHasAmbient[(((pcx + dx) & 7) << 3) | ((pcz + dz) & 7)] = SpatialVisibilityCache.hasAmbientInNeighborhood(this.aeterna$rawAmbientGrid, dx, dz);
         this.aeterna$skipAmbientParticles = !any;
      } else {
         if (this.aeterna$dimHasAmbientParticles) { this.aeterna$skipAmbientParticles = false; Arrays.fill(this.aeterna$animChunkHasAmbient, true); }
         boolean cullRooms = ParticleCulling.spawnCullActive && CullState.visibleTiles != 0L && CullState.mask != null;
         for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            int cx = pcx + dx, cz = pcz + dz;
            if (cullRooms && !CullState.mask.keeps(cx, cz)) continue;
            int slot = ((cx & 7) << 3) | (cz & 7);
            this.aeterna$animChunkKeys[slot] = ((long)cx << 32) | (cz & 0xFFFFFFFFL); this.aeterna$animChunks[slot] = source.getChunk(cx, cz, ChunkStatus.FULL, false);
         }
      }
   }

   @Inject(method = "animateTick", at = @At("RETURN")) private void aeterna$endAnimateTick(int x, int y, int z, CallbackInfo ci) { Arrays.fill(this.aeterna$animChunks, null); this.aeterna$inAnimateTick = false; this.aeterna$lastAnimateCulled = false; }
   @Inject(method = "unload(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("HEAD")) private void aeterna$onUnloadChunk(LevelChunk c, CallbackInfo ci) { this.aeterna$biomeDirty = true; GpuRegionBatchManager.unloadChunk(c.getPos().x(), c.getPos().z()); }
   @Inject(method = "sendBlockUpdated", at = @At("HEAD")) private void aeterna$onBlockUpdated(BlockPos pos, BlockState oldS, BlockState newS, int flags, CallbackInfo ci) {
      boolean os = oldS.isSolidRender(), ns = newS.isSolidRender();
      if ((oldS.canOcclude() && os) != (newS.canOcclude() && ns)) SpatialVisibilityCache.noteBlockGeometryChange();
      DungeonCullEngine.onBlockChanged(pos.getX(), pos.getY(), pos.getZ(), os, ns);
   }
   @Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD")) private void aeterna$onSectionDirty(int sx, int sy, int sz, CallbackInfo ci) { if (!GpuRegionBatchManager.cells().isEmpty()) SpatialVisibilityCache.invalidateSection(sx, sy, sz); }
   @Inject(method = "setSectionRangeDirty", at = @At("HEAD")) private void aeterna$onRangeDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
      SpatialVisibilityCache.noteBlockGeometryChange();
      if (!GpuRegionBatchManager.cells().isEmpty()) for (int y = minY; y <= maxY; y++) for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) SpatialVisibilityCache.invalidateSection(x, y, z);
   }

   @WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
   private BlockState aeterna$fastAnimateBlockState(ClientLevel self, BlockPos pos, Operation<BlockState> orig) {
      this.aeterna$lastAnimateCulled = false;
      if (!Aeterna.enabled) { this.aeterna$lastAnimateState = null; return orig.call(self, pos); }
      int x = pos.getX(), y = pos.getY(), z = pos.getZ();
      if (ParticleCulling.spawnCullActive && CullState.visibleTiles != 0L && !CullState.keepsBlock(x, z)) {
         BlockState air = Blocks.AIR.defaultBlockState();
         this.aeterna$lastAnimateState = air; this.aeterna$lastAnimatePosLong = pos.asLong(); this.aeterna$lastAnimateCulled = true;
         return air;
      }
      int cx = x >> 4, cz = z >> 4;
      LevelChunk chunk;
      if (this.aeterna$inAnimateTick) {
         int slot = ((cx & 7) << 3) | (cz & 7); long key = ((long)cx << 32) | (cz & 0xFFFFFFFFL);
         if (this.aeterna$animChunkKeys[slot] == key) { chunk = this.aeterna$animChunks[slot]; this.aeterna$lastAnimateHasAmbient = this.aeterna$dimHasAmbientParticles || this.aeterna$animChunkHasAmbient[slot]; }
         else { chunk = self.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false); this.aeterna$animChunkKeys[slot] = key; this.aeterna$animChunks[slot] = chunk; this.aeterna$animChunkHasAmbient[slot] = true; this.aeterna$lastAnimateHasAmbient = true; }
      } else { chunk = self.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false); this.aeterna$lastAnimateHasAmbient = true; }
      BlockState state = Blocks.AIR.defaultBlockState();
      if (chunk != null && y >= self.getMinY() && y < self.getMaxY()) {
         int secIdx = self.getSectionIndex(y); LevelChunkSection[] sections = chunk.getSections();
         if (secIdx >= 0 && secIdx < sections.length && sections[secIdx] != null && !sections[secIdx].hasOnlyAir()) state = sections[secIdx].getBlockState(x & 15, y & 15, z & 15);
      }
      this.aeterna$lastAnimateState = state; this.aeterna$lastAnimatePosLong = pos.asLong();
      return state;
   }

   @Inject(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/state/BlockState;getBlock()Lnet/minecraft/world/level/block/Block;", ordinal = 0), cancellable = true)
   private void aeterna$skipAirAnimateTick(int x, int y, int z, int r, RandomSource rng, @Nullable Block marker, BlockPos.MutableBlockPos pos, CallbackInfo ci) {
      if (Aeterna.enabled && marker == null && this.aeterna$lastAnimateState != null && this.aeterna$lastAnimateState.isAir() && (this.aeterna$lastAnimateCulled || this.aeterna$skipAmbientParticles || !this.aeterna$lastAnimateHasAmbient)) ci.cancel();
   }
   @WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"))
   private FluidState aeterna$fastAnimateFluidState(ClientLevel self, BlockPos pos, Operation<FluidState> orig) { return !AETERNA$POLYDIUM_LOADED && Aeterna.enabled && this.aeterna$lastAnimateState != null && pos.asLong() == this.aeterna$lastAnimatePosLong ? this.aeterna$lastAnimateState.getFluidState() : orig.call(self, pos); }
   @WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"))
   private Object aeterna$fastAnimateAmbientParticles(EnvironmentAttributeSystem sys, EnvironmentAttribute<?> attr, BlockPos pos, Operation<Object> orig) { return Aeterna.enabled && attr == EnvironmentAttributes.AMBIENT_PARTICLES && (this.aeterna$lastAnimateCulled || this.aeterna$skipAmbientParticles || !this.aeterna$lastAnimateHasAmbient) ? Collections.emptyList() : orig.call(sys, attr, pos); }
   @ModifyVariable(method = "setServerVerifiedBlockState", at = @At("HEAD"), argsOnly = true)
   private int aeterna$prioritizeNearbyServerBlockUpdates(int flags, BlockPos pos, BlockState state) {
      if (!Aeterna.enabled || !Aeterna.immediateServerBlockUpdates || (flags & 8) != 0) return flags;
      Player p = Minecraft.getInstance().player;
      if (p == null) return flags;
      double r2 = Aeterna.serverBlockUpdateRadius * Aeterna.serverBlockUpdateRadius;
      if (pos.distToCenterSqr(p.getX(), p.getY(), p.getZ()) <= r2) return flags | 8;
      Vec3 cam = com.engineerclient.misc.Zpew.cameraPos();
      return cam != null && pos.distToCenterSqr(cam.x, cam.y, cam.z) <= r2 ? flags | 8 : flags;
   }
}
