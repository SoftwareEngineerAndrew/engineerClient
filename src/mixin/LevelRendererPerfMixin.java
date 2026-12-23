package adm.mixin;

import adm.features.performance.PerfMonitor;
import adm.kit.WorldRender;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelRenderer.class)
public class LevelRendererPerfMixin {
    @Inject(method = "compileSections", at = @At("HEAD"))
    private void adm$perfCompStart(CameraRenderState cam, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_CHK_COMP);
    }

    @Inject(method = "compileSections", at = @At("RETURN"))
    private void adm$perfCompEnd(CameraRenderState cam, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_CHK_COMP);
    }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"))
    private void adm$perfPrepStart(Matrix4fc mat, boolean oit, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        PerfMonitor.beginStage(PerfMonitor.RAW_CHK_PREP);
    }

    @Inject(method = "prepareChunkRenders", at = @At("RETURN"))
    private void adm$perfPrepEnd(Matrix4fc mat, boolean oit, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        PerfMonitor.endStage(PerfMonitor.RAW_CHK_PREP);
    }

    @Inject(method = "prepareChunkRendersIndirect", at = @At("HEAD"))
    private void adm$perfPrepIndStart(Matrix4fc mat, boolean oit, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        PerfMonitor.beginStage(PerfMonitor.RAW_CHK_PREP);
    }

    @Inject(method = "prepareChunkRendersIndirect", at = @At("RETURN"))
    private void adm$perfPrepIndEnd(Matrix4fc mat, boolean oit, CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        PerfMonitor.endStage(PerfMonitor.RAW_CHK_PREP);
    }

    @Inject(method = "submitEntities", at = @At("HEAD"))
    private void adm$perfRndEntStart(PoseStack pose, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RND_ENT);
    }

    @Inject(method = "submitEntities", at = @At("RETURN"))
    private void adm$perfRndEntEnd(PoseStack pose, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RND_ENT);
        WorldRender.render(pose, state, collector);
    }

    @Inject(method = "submitBlockEntities", at = @At("HEAD"))
    private void adm$perfRndBeStart(PoseStack pose, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        PerfMonitor.beginStage(PerfMonitor.RAW_RND_BE);
    }

    @Inject(method = "submitBlockEntities", at = @At("RETURN"))
    private void adm$perfRndBeEnd(PoseStack pose, LevelRenderState state, SubmitNodeCollector collector, CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_RND_BE);
    }
}
