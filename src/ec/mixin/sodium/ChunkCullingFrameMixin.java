package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.ChunkCulling;
import com.engineerclient.culling.CullState;
import com.engineerclient.performance.ChunkBuildState;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// at SodiumWorldRenderer.setupTerrain first section-manager call (camera pos): ChunkCulling solves the masks. Graph mask
// changed -> graph pass + lists; only the view mask changed -> the lists are re-read from the tree this frame (the collector
// filters them), as Sodium does on camera move. Epochs, not a return value: any solve this frame (entity / vanilla hooks
// included) is seen. Iris shadow pass: not solved, nothing culled (CullState.culls).
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public class ChunkCullingFrameMixin {
    @Shadow(remap = false) private boolean needsGraphUpdate;
    @Shadow(remap = false) private boolean needsRenderListUpdate;
    @Unique private long ec$graphSeen = -1L;
    @Unique private long ec$viewSeen = -1L;

    @Inject(method = "prepareFrame", at = @At("HEAD"), remap = false, require = 0)
    private void ec$chunkCulling(Vector3dc cameraPosition, CallbackInfo ci) {
        if (ChunkBuildState.shadowPass()) {
            return;
        }
        CullState.markSodiumFrame();
        ChunkCulling.frame(cameraPosition.x(), cameraPosition.y(), cameraPosition.z());
        long graph = CullState.maskEpoch;
        long view = CullState.viewEpoch;
        if (graph != this.ec$graphSeen) {
            this.ec$graphSeen = graph;
            this.ec$viewSeen = view;
            this.needsGraphUpdate = true;
            this.needsRenderListUpdate = true;
        } else if (view != this.ec$viewSeen) {
            this.ec$viewSeen = view;
            this.needsRenderListUpdate = true;
        }
    }
}
