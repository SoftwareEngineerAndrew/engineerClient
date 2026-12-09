package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.CullState;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.VisibleChunkCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// Render-list add from the section tree (or FallbackVisibleChunkCollector without a tree): a column outside the view mask
// is not listed -> not drawn (Iris shadow pass: everything listed). Catches sections that bypass the occlusion prune (Sodium's nearby-section pass).
// Zero-alloc @WrapWithCondition on the add itself (a cancellable HEAD @Inject allocated a CallbackInfo per section).
// Target pinned against Sodium 0.9.4 by CullHookPinTest; CullState.culls refuses a mask not validated this frame.
@Pseudo
@Mixin(value = VisibleChunkCollector.class, remap = false)
public class ChunkCullingCollectorMixin {
    @WrapWithCondition(
        method = "visit(III)V",
        at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderList;add(I)V"),
        remap = false,
        require = 1
    )
    private boolean ec$listUnlessHiddenRoom(
        ChunkRenderList list, int sectionIndex, @Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 2) int z
    ) {
        return !CullState.culls(x, z);
    }
}
