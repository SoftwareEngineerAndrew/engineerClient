package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.ChunkCulling;
import com.engineerclient.culling.CullState;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// at SodiumWorldRenderer.setupTerrain first section-manager call (camera pos): ChunkCulling picks kept columns; changed ->
// render lists rebuilt this frame (flag read by finalizeRenderLists later in setup), as Sodium does on camera move
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public class ChunkCullingFrameMixin {
    @Shadow(remap = false) private boolean needsGraphUpdate;
    @Shadow(remap = false) private boolean needsRenderListUpdate;

    @Inject(method = "prepareFrame", at = @At("HEAD"), remap = false, require = 0)
    private void ec$chunkCulling(Vector3dc cameraPosition, CallbackInfo ci) {
        if (ChunkCulling.frame(cameraPosition.x(), cameraPosition.y(), cameraPosition.z())) {
            this.needsGraphUpdate = true;
            this.needsRenderListUpdate = true;
        }
    }

    @Inject(method = "isBoxVisible", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ec$cullBoxInHiddenRoom(
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (CullState.cullsBox(minX, minZ, maxX, maxZ)) {
            cir.setReturnValue(false);
        }
    }
}
