package com.engineerclient.mixin;

import com.engineerclient.culling.ChunkCulling;
import com.engineerclient.culling.CullState;
import com.engineerclient.culling.DungeonCullEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Vanilla SectionOcclusionGraph fallback for Chunk Culling when Sodium 0.9 is not installed.
 * Stays completely idle whenever Sodium's hooks are active ([CullState.sodiumHook]).
 */
@Mixin(SectionOcclusionGraph.class)
public class VanillaChunkCullingMixin {
    @Shadow @Final private AtomicBoolean needsFrustumUpdate;

    @Inject(method = "consumeFrustumUpdate", at = @At("HEAD"))
    private void ec$markVanillaDirty(CallbackInfoReturnable<Boolean> cir) {
        if (CullState.sodiumHook || !ChunkCulling.INSTANCE.getEnabled()) return;
        Minecraft mc = Minecraft.getInstance();
        DungeonCullEngine.updateFromCamera(mc.level, mc.gameRenderer.mainCamera());
        if (CullState.vanillaDirty) {
            CullState.vanillaDirty = false;
            this.needsFrustumUpdate.set(true);
        }
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void ec$filterVanillaSections(
        Frustum frustum,
        List<RenderSection> visibleSections,
        List<RenderSection> nearbySections,
        CallbackInfo ci
    ) {
        if (CullState.sodiumHook || !ChunkCulling.INSTANCE.getEnabled()) return;
        CullState.newFrame();
        Minecraft mc = Minecraft.getInstance();
        DungeonCullEngine.updateFromCamera(mc.level, mc.gameRenderer.mainCamera());
        if (CullState.mask == null) return;
        ec$filterList(visibleSections);
        ec$filterList(nearbySections);
    }

    @Unique
    private static void ec$filterList(List<RenderSection> sections) {
        for (int i = sections.size() - 1; i >= 0; i--) {
            long node = sections.get(i).getSectionNode();
            if (CullState.cullsVanilla(SectionPos.x(node), SectionPos.z(node))) {
                sections.remove(i);
            }
        }
    }
}
