package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.CullMask;
import com.engineerclient.culling.CullState;
import com.engineerclient.culling.RenderSectionCoordAccess;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller;
import net.caffeinemc.mods.sodium.client.util.collections.WriteQueue;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Prunes rooms outside the graph mask (CullState: view-independent) during Sodium's OcclusionCuller BFS (runs on Sodium's async cull thread): culled sections
// are never visited, added to the visible tree, or scheduled for meshing. ChunkCullingFrameMixin forces a graph update
// when the graph mask changes; until that pass lands the stale-graph fallback (ChunkBuildManagerMixin) walks the frustum.
// Zero-alloc: @WrapWithCondition at the two visitNode call sites (a cancellable HEAD @Inject allocated one CallbackInfo
// per neighbour probe: ~27 MB/s). The mask is snapshotted once per pass so a pass never mixes two masks.
@Pseudo
@Mixin(value = OcclusionCuller.class, remap = false)
public abstract class ChunkCullingOcclusionMixin {
    @Unique private @Nullable CullMask ec$passMask;

    @Inject(method = "findVisible", at = @At("HEAD"), remap = false, require = 1)
    private void ec$snapshotMask(CallbackInfo ci) {
        // epoch first: a mask change between the two reads leaves the published epoch older than the mask = one extra
        // stale-graph fallback pass (safe), never a newer epoch than the mask the pass prunes with
        com.engineerclient.performance.ChunkBuildState.passStartEpoch = CullState.maskEpoch;
        com.engineerclient.performance.ChunkBuildState.passStartHooked = true;
        CullMask m = CullState.graphMask;
        // CullHealth: a mask older than the previous rendered frame is never pruned with (fail open, counted)
        this.ec$passMask = m != null && !com.engineerclient.culling.CullHealth.freshForGraph() ? null : m;
    }

    @WrapWithCondition(
        method = {"tryVisitNode", "tryInitNode"},
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/occlusion/OcclusionCuller;visitNode(Lnet/caffeinemc/mods/sodium/client/util/collections/WriteQueue;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;IZZZ)V"
        ),
        remap = false,
        require = 2
    )
    private boolean ec$visitUnlessHiddenRoom(
        OcclusionCuller self, WriteQueue<RenderSection> queue, RenderSection section, int direction, boolean local, boolean regular, boolean wide
    ) {
        CullMask m = this.ec$passMask;
        if (m == null || !(section instanceof RenderSectionCoordAccess coords)) {
            return true;
        }
        return m.keeps(coords.ec$chunkX(), coords.ec$chunkZ());
    }
}
