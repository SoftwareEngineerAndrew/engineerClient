package com.engineerclient.mixin;

import com.engineerclient.pov.PosePov;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// While the feeds fill the screen the world under the leap menu can't be seen, so it isn't drawn at all.
@Mixin(GameRenderer.class)
public class PosePovRenderMixin {
    @Inject(method = "renderLevel()V", at = @At("HEAD"), cancellable = true)
    private void dc$skipHiddenWorld(CallbackInfo ci) {
        if (!PosePov.INSTANCE.coversWorld()) return;
        PosePov.INSTANCE.renderQueued();
        ci.cancel();
    }

    @Inject(method = "renderLevel()V", at = @At("RETURN"))
    private void dc$renderPosePov(CallbackInfo ci) {
        PosePov.INSTANCE.renderQueued();
    }
}
