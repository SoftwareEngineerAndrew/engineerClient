package adm.mixin;

import adm.features.keybinds.Keybinds;
import adm.line.Encoder;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Inject(method = "handleAccumulatedMovement", at = @At("RETURN"))
    private void adm$frame(CallbackInfo ci) {
        Encoder.INSTANCE.frame();
    }

    @Inject(method = "onButton", at = @At("TAIL"))
    private void adm$onMouseButton(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
        if (info != null) {
            Keybinds.onMousePress(info.button(), action);
            adm.ec.features.ModuleManager.onMousePress(info.button(), action);
        }
    }
}
