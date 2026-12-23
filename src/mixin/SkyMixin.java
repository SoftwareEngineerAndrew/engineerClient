package adm.mixin;

import adm.features.clutter.Clutter;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Skips the sky disc, sun, moon, stars, and sunrise pass so Black Sky renders a true pitch-black sky (and saves a GPU pass).
@Mixin(SkyRenderer.class)
public class SkyMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void adm$blackSky(GpuBufferSlice fogBuffer, SkyRenderState state, CallbackInfo ci) {
        if (Clutter.blackSky()) ci.cancel();
    }
}
