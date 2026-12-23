package adm.mixin;

import adm.features.performance.DungeonCull;
import adm.features.performance.Performance;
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

@Mixin(SectionOcclusionGraph.class)
public class DungeonChunkCullMixin {
    @Shadow @Final private AtomicBoolean needsFrustumUpdate;

    @Inject(method = "consumeFrustumUpdate", at = @At("HEAD"))
    private void adm$refreshDungeonCull(CallbackInfoReturnable<Boolean> cir) {
        if (!Performance.dungeonCullingOn()) return;
        Minecraft mc = Minecraft.getInstance();
        DungeonCull.updateFromCamera(mc.level, mc.gameRenderer.mainCamera());
        if (DungeonCull.vanillaDirty) {
            DungeonCull.vanillaDirty = false;
            this.needsFrustumUpdate.set(true);
        }
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void adm$filterDungeonSections(
        Frustum frustum,
        List<RenderSection> visibleSections,
        List<RenderSection> nearbySections,
        CallbackInfo ci
    ) {
        if (!Performance.dungeonCullingOn()) return;
        Minecraft mc = Minecraft.getInstance();
        DungeonCull.updateFromCamera(mc.level, mc.gameRenderer.mainCamera());
        if (!DungeonCull.inDungeonAny) return;
        adm$filterList(visibleSections);
        adm$filterList(nearbySections);
    }

    @Unique
    private static void adm$filterList(List<RenderSection> list) {
        // In-place compaction preserves order in O(n) instead of O(n^2) ArrayList.remove shifts.
        int write = 0;
        int n = list.size();
        for (int read = 0; read < n; read++) {
            RenderSection sec = list.get(read);
            long node = sec.getSectionNode();
            if (!DungeonCull.cullsSection(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node))) {
                if (write != read) list.set(write, sec);
                write++;
            }
        }
        for (int i = n - 1; i >= write; i--) {
            list.remove(i);
        }
    }
}
