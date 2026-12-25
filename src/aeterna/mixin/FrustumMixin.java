package io.github.aeterna.mixin;

import io.github.aeterna.culling.FrustumAccessor;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.FrustumIntersection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(Frustum.class)
public abstract class FrustumMixin implements FrustumAccessor {
   @Shadow
   @Final
   private FrustumIntersection intersection;

   @Shadow
   private double camX;

   @Shadow
   private double camY;

   @Shadow
   private double camZ;

   @Override
   public boolean aeterna$testAab(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
      return this.intersection.testAab(
         (float)(minX - this.camX),
         (float)(minY - this.camY),
         (float)(minZ - this.camZ),
         (float)(maxX - this.camX),
         (float)(maxY - this.camY),
         (float)(maxZ - this.camZ)
      );
   }
}
