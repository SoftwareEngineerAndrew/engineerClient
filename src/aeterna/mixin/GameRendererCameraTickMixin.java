package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.latency.SameTickCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// L20: GameRenderer.tick steps the camera before the entities tick; SameTickCamera runs it right after them instead.
@Mixin(GameRenderer.class)
abstract class GameRendererCameraTickMixin {
   @WrapOperation(method = "tick()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;tick()V"))
   private void aeterna$deferCameraTick(Camera camera, Operation<Void> original) {
      Entity e = camera.entity();
      if (!SameTickCamera.defer(camera, e == null ? Float.NaN : e.getEyeHeight())) {
         original.call(camera);
      }
   }
}
