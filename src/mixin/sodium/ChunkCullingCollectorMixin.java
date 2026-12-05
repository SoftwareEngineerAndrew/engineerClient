package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.ChunkCulling;
import com.engineerclient.culling.CullState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Sodium render-list add (from section tree, or FallbackVisibleChunkCollector w/o tree). ChunkCulling-culled section not listed ->
// not drawn, but stays in Sodium's tree: still built, updated, counted visible.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.lists.VisibleChunkCollector", remap = false)
public class ChunkCullingCollectorMixin {

    @Inject(method = "visit(III)V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ec$chunkCulling(int x, int y, int z, CallbackInfo ci) {
        if (CullState.culls(x, z)) ci.cancel();
    }
}
