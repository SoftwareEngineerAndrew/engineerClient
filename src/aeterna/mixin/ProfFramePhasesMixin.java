package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: times the Minecraft.runTick / renderFrame work outside tick + extract + render (packets, tasks, sound,
// mouse, surface reconfigure, end-of-frame, FPS limiter) so worst frames stop being mostly "unaccounted".
// require = 0: a moved call site only loses one phase (summary "phaseHooksSeen" shows which fired), never crashes.
@Mixin(Minecraft.class)
abstract class ProfFramePhasesMixin {
   private static final String PACKETS = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V";
   private static final String TASKS = "Lnet/minecraft/client/Minecraft;runAllTasks()V";
   private static final String TEXTURES = "Lnet/minecraft/client/renderer/texture/TextureManager;tick()V";
   private static final String SOUND = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V";
   private static final String MOUSE = "Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V";
   private static final String FULLSCREEN = "Lcom/mojang/blaze3d/platform/Window;updateFullscreenIfChanged()V";
   private static final String CONFIGURE = "Lcom/mojang/renderpearl/api/device/GpuSurface;configure(Lcom/mojang/renderpearl/api/device/GpuSurface$Configuration;)V";
   private static final String GUI_UPDATE = "Lnet/minecraft/client/gui/Gui;update()V";
   private static final String LEVEL_UPDATE = "Lnet/minecraft/client/multiplayer/ClientLevel;update()V";
   private static final String RENDERER_UPDATE = "Lnet/minecraft/client/renderer/GameRenderer;update(Lnet/minecraft/client/DeltaTracker;)V";
   private static final String PICK = "Lnet/minecraft/client/Minecraft;pick(F)V";
   private static final String PENDING = "Lcom/mojang/blaze3d/systems/RenderSystem;executePendingTasks()V";
   private static final String UNIFORMS = "Lnet/minecraft/client/renderer/DynamicGpuData;reset()V";
   private static final String LEVEL_END = "Lnet/minecraft/client/renderer/LevelRenderer;endFrame()V";
   private static final String FPS_LIMIT = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V";

   // --- runTick ---
   @Inject(method = "runTick", at = @At(value = "INVOKE", target = PACKETS), require = 0)
   private void aeterna$packetsBegin(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.PACKETS); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = PACKETS, shift = At.Shift.AFTER), require = 0)
   private void aeterna$packetsEnd(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.PACKETS); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = TASKS), require = 0)
   private void aeterna$tasksBegin(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.TASKS); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = TASKS, shift = At.Shift.AFTER), require = 0)
   private void aeterna$tasksEnd(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.TASKS); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = TEXTURES), require = 0)
   private void aeterna$texturesBegin(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.TEXTURES_TICK); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = TEXTURES, shift = At.Shift.AFTER), require = 0)
   private void aeterna$texturesEnd(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.TEXTURES_TICK); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = SOUND), require = 0)
   private void aeterna$soundBegin(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.SOUND); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = SOUND, shift = At.Shift.AFTER), require = 0)
   private void aeterna$soundEnd(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.SOUND); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = MOUSE), require = 0)
   private void aeterna$mouseBegin(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.MOUSE); }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = MOUSE, shift = At.Shift.AFTER), require = 0)
   private void aeterna$mouseEnd(boolean advance, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.MOUSE); }

   // --- renderFrame ---
   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = FULLSCREEN), require = 0)
   private void aeterna$fullscreenBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.FULLSCREEN); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = FULLSCREEN, shift = At.Shift.AFTER), require = 0)
   private void aeterna$fullscreenEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.FULLSCREEN); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = CONFIGURE), require = 0)
   private void aeterna$configureBegin(boolean renderLevel, CallbackInfo ci) {
      AeternaProfiler.phaseBegin(ProfPhases.SURFACE_CONFIGURE);
   }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = CONFIGURE, shift = At.Shift.AFTER), require = 0)
   private void aeterna$configureEnd(boolean renderLevel, CallbackInfo ci) {
      AeternaProfiler.phaseEnd(ProfPhases.SURFACE_CONFIGURE);
      AeternaProfiler.event("surfaceConfigure", AeternaProfiler.windowDetail(), false);
   }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = GUI_UPDATE), require = 0)
   private void aeterna$guiUpdateBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.GUI_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = GUI_UPDATE, shift = At.Shift.AFTER), require = 0)
   private void aeterna$guiUpdateEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.GUI_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = LEVEL_UPDATE), require = 0)
   private void aeterna$levelUpdateBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.LEVEL_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = LEVEL_UPDATE, shift = At.Shift.AFTER), require = 0)
   private void aeterna$levelUpdateEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.LEVEL_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = RENDERER_UPDATE), require = 0)
   private void aeterna$rendererUpdateBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.RENDERER_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = RENDERER_UPDATE, shift = At.Shift.AFTER), require = 0)
   private void aeterna$rendererUpdateEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.RENDERER_UPDATE); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = PICK), require = 0)
   private void aeterna$pickBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.PICK); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = PICK, shift = At.Shift.AFTER), require = 0)
   private void aeterna$pickEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.PICK); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = PENDING), require = 0)
   private void aeterna$pendingBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.PENDING_TASKS); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = PENDING, shift = At.Shift.AFTER), require = 0)
   private void aeterna$pendingEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.PENDING_TASKS); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = UNIFORMS), require = 0)
   private void aeterna$uniformsBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.DYNAMIC_UNIFORMS_RESET); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = UNIFORMS, shift = At.Shift.AFTER), require = 0)
   private void aeterna$uniformsEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.DYNAMIC_UNIFORMS_RESET); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = LEVEL_END), require = 0)
   private void aeterna$levelEndBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.LEVEL_END_FRAME); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = LEVEL_END, shift = At.Shift.AFTER), require = 0)
   private void aeterna$levelEndEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.LEVEL_END_FRAME); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = FPS_LIMIT), require = 0)
   private void aeterna$fpsLimitBegin(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.FPS_LIMIT); }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = FPS_LIMIT, shift = At.Shift.AFTER), require = 0)
   private void aeterna$fpsLimitEnd(boolean renderLevel, CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.FPS_LIMIT); }
}
