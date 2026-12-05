package com.devgineerclient.mixin;

import com.devgineerclient.DevgineerClient;
import com.devgineerclient.misc.RenderTweaks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// GlDevice disables buffer storage on NVIDIA, leaving uploads on the map-every-time fallback; false gives it persistent mapped buffers.
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice")
public class RenderTweaksBufferStorageMixin {

    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/BufferStorage;create(Lorg/lwjgl/opengl/GLCapabilities;Ljava/util/Set;Z)Lcom/mojang/renderpearl/backend/opengl/BufferStorage;"), index = 2, require = 0)
    private boolean dc$persistentBuffers(boolean disable) {
        if (!disable) return false;
        boolean on = false;
        try { on = RenderTweaks.INSTANCE.getPersistentBuffers(); } catch (Throwable ignored) {}
        if (on) DevgineerClient.INSTANCE.getLogger().info("[dc] Render Tweaks: persistent buffers on (NVIDIA)");
        return !on;
    }
}
