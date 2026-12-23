package adm.mixin;

import adm.features.performance.FramePacer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelRenderer.class)
public class AsyncChunkCompileMixin {
    @Redirect(
        method = "compileSections",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V"
        )
    )
    private void adm$preferAsyncCompile(SectionRenderDispatcher.RenderSection section, RenderSectionRegion region) {
        if (FramePacer.asyncCompileOn()) {
            section.compileAsync(region);
        } else {
            section.compileSync(region);
        }
    }
}
