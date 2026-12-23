package adm.mixin;

import adm.features.screens.FastReload;
import adm.features.screens.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LoadingOverlay.class)
public class LoadingOverlayMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private long fadeOutStart;

    @Inject(method = "isReadyToFadeOut", at = @At("HEAD"), cancellable = true)
    private void adm$skipFadeInWait(CallbackInfoReturnable<Boolean> cir) {
        if (Screens.hidesLoadingScreen()) cir.setReturnValue(true);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void adm$instantDismiss(CallbackInfo ci) {
        if (!Screens.hidesLoadingScreen() || this.fadeOutStart == -1L) return;
        if (this.minecraft.gui.overlay() == (Object) this) {
            this.minecraft.gui.setOverlay(null);
            FastReload.launchStage2IfPending();
        } else if (this.minecraft.gui.overlay() == null) {
            FastReload.launchStage2IfPending();
        }
    }
}
