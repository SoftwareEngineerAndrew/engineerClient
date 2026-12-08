package com.devgineerclient.mixin;
import com.devgineerclient.recorder.ThumbCapture; import net.minecraft.client.Minecraft; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Minecraft.class)
public class RecThumbFrameMixin {
@Inject(method = "renderFrame(Z)V", at = @At("RETURN"), require = 0, expect = 0) private void dc$recThumbFrame(boolean advanceGameTime, CallbackInfo ci) { try { ThumbCapture.INSTANCE.onFrameEnd(); } catch (Throwable ignored) { } } }
