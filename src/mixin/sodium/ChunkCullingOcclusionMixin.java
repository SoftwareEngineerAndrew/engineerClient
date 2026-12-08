package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.CullState;
import com.engineerclient.culling.RenderSectionCoordAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Prunes hidden dungeon rooms directly during Sodium's OcclusionCuller BFS traversal so culled sections
// are never visited, added to the visible section tree, or scheduled for chunk meshing.
// ChunkCullingFrameMixin sets needsGraphUpdate = true whenever CullMask changes so newly opened rooms appear same-frame.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller", remap = false)
public class ChunkCullingOcclusionMixin {
    @Inject(
        method = "visitNode(Lnet/caffeinemc/mods/sodium/client/util/collections/WriteQueue;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;IZZZ)V",
        at = @At("HEAD"),
        cancellable = true,
        remap = false,
        require = 0
    )
    private void ec$pruneHiddenDungeonNode(
        @Coerce Object queue,
        @Coerce Object section,
        int incomingDirection,
        boolean visibleWide,
        boolean visibleRegular,
        boolean visibleLocal,
        CallbackInfo ci
    ) {
        if (section instanceof RenderSectionCoordAccess coords
            && CullState.cullsColumnQuiet(coords.ec$chunkX(), coords.ec$chunkZ())) {
            ci.cancel();
        }
    }
}
