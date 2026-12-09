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
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;

// at SodiumWorldRenderer.setupTerrain first section-manager call (camera pos): ChunkCulling picks kept columns; changed ->
// render lists rebuilt this frame (flag read by finalizeRenderLists later in setup), as Sodium does on camera move
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public class ChunkCullingFrameMixin {
    @Shadow(remap = false) private boolean needsGraphUpdate;
    @Shadow(remap = false) private boolean needsRenderListUpdate;

    @Inject(method = "prepareFrame", at = @At("HEAD"), remap = false, require = 0)
    private void ec$chunkCulling(Vector3dc cameraPosition, CallbackInfo ci) {
        CullState.markSodiumFrame();
        if (ChunkCulling.frame(cameraPosition.x(), cameraPosition.y(), cameraPosition.z())) {
            this.needsGraphUpdate = true;
            this.needsRenderListUpdate = true;
        }
    }

    // Zero-alloc: @ModifyReturnValue instead of a cancellable HEAD inject (CallbackInfoReturnable per call).
    @ModifyReturnValue(method = "isBoxVisible", at = @At("RETURN"), remap = false, require = 0)
    private boolean ec$cullBoxInHiddenRoom(
        boolean visible,
        @Local(argsOnly = true, ordinal = 0) double minX,
        @Local(argsOnly = true, ordinal = 2) double minZ,
        @Local(argsOnly = true, ordinal = 3) double maxX,
        @Local(argsOnly = true, ordinal = 5) double maxZ
    ) {
        return visible && !CullState.cullsBox(minX, minZ, maxX, maxZ);
    }
}
