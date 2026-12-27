package adm.mixin;

import adm.features.keybinds.Keybinds;
import adm.line.Encoder;
import com.engineerclient.misc.RandomStuff;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonInfo;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Shadow
    private double xpos;
    @Shadow
    private double ypos;

    @Unique
    private double adm$beforeX;
    @Unique
    private double adm$beforeY;
    @Unique
    private boolean adm$hasCachedCursor;

    @Inject(method = "grabMouse", at = @At(value = "FIELD", target = "Lnet/minecraft/client/MouseHandler;xpos:D", ordinal = 0, opcode = Opcodes.PUTFIELD))
    private void adm$cacheCursorPosition(CallbackInfo ci) {
        this.adm$beforeX = this.xpos;
        this.adm$beforeY = this.ypos;
        this.adm$hasCachedCursor = true;
        RandomStuff.markCursorClosed();
    }

    @WrapOperation(method = "releaseMouse", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;releaseMouse(Lcom/mojang/blaze3d/platform/Window;DD)V"))
    private void adm$correctCursorPosition(Window window, double x, double y, Operation<Void> original) {
        if (this.adm$hasCachedCursor
                && Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?>
                && RandomStuff.shouldHookMouse()) {
            this.xpos = this.adm$beforeX;
            this.ypos = this.adm$beforeY;
            original.call(window, this.adm$beforeX, this.adm$beforeY);
            // In MC 26.3, InputConstants.releaseMouse warps BEFORE exiting SDL3 relative mouse mode,
            // which can re-center the cursor on exit. Re-warp after relative mode is disabled.
            if (window != null && window.handle() != 0L && !io.github.aeterna.latency.InstantMenuCursor.isDeferred()) {
                org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(window.handle(), (float) this.adm$beforeX, (float) this.adm$beforeY);
            }
            return;
        }
        original.call(window, x, y);
    }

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
