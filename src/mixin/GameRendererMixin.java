package com.engineerclient.mixin;
import com.adm.features.impl.render.Camera; import com.engineerclient.pov.PosePov; import com.engineerclient.render.Visibility; import com.engineerclient.visual.PerfMonitor; import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Options; import net.minecraft.client.renderer.GameRenderer; import net.minecraft.client.renderer.state.level.CameraRenderState; import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(GameRenderer.class)
public class GameRendererMixin {
@Redirect(method = "extractOptions()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getMenuBackgroundBlurriness()I"))
private int ec$blurRadius(Options options) { return Visibility.INSTANCE.blursGui() ? Visibility.INSTANCE.blurRadius() : options.getMenuBackgroundBlurriness(); }
@Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V"), require = 0, expect = 0) private void ec$perfWorldBegin(CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.WORLD); }
@Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfWorldEnd(CallbackInfo ci) { PerfMonitor.end(PerfMonitor.WORLD); }
@Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"), require = 0, expect = 0) private void ec$perfGuiBegin(CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.GUI); }
@Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V", shift = At.Shift.AFTER), require = 0, expect = 0) private void ec$perfGuiEnd(CallbackInfo ci) { PerfMonitor.end(PerfMonitor.GUI); }
@Inject(method = "renderLevel()V", at = @At("HEAD"), cancellable = true) private void dc$skipHiddenWorld(CallbackInfo ci) { if (!PosePov.INSTANCE.coversWorld()) return; PosePov.INSTANCE.renderQueued(); ci.cancel(); }
@Inject(method = "renderLevel()V", at = @At("RETURN")) private void dc$renderPosePov(CallbackInfo ci) { PosePov.INSTANCE.renderQueued(); }
@Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true) private void ec$noHurtCamera(CameraRenderState cameraState, PoseStack poseStack, CallbackInfo ci) { if (Camera.noHurtCamera()) ci.cancel(); } }
