package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.BuilderLaneAccess;
import com.engineerclient.performance.IdleLaneAccess;
import java.lang.reflect.Field;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The builder's job queue as the idle pre-mesh lane (C1-2). ChunkJobQueue is package-private (no Java source can name it for a
// @Shadow), so the field is read once by reflection when the builder is created (once per renderer).
@Pseudo
@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class ChunkBuilderLaneMixin implements BuilderLaneAccess {
   @Unique private @Nullable IdleLaneAccess ec$lane;

   @Inject(method = "<init>", at = @At("RETURN"), remap = false)
   private void ec$findLane(ClientLevel level, ChunkVertexType vertexType, CallbackInfo ci) {
      try {
         Field f = ChunkBuilder.class.getDeclaredField("queue");
         f.setAccessible(true);
         if (f.get(this) instanceof IdleLaneAccess lane) {
            this.ec$lane = lane;
         }
      } catch (ReflectiveOperationException | RuntimeException e) {
         io.github.aeterna.Aeterna.LOG.error("[CHUNKBUILD][IDLE_LANE] queue field not readable, idle lane off: {}", e.toString());
      }
      if (this.ec$lane == null) {
         io.github.aeterna.Aeterna.LOG.warn("[CHUNKBUILD][IDLE_LANE] builder queue has no idle lane (ChunkJobQueueIdleMixin not applied): pre-mesh uses Sodium's queue");
      }
   }

   @Override
   public @Nullable IdleLaneAccess ec$lane() {
      return this.ec$lane;
   }
}
