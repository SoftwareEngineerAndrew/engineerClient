package io.github.aeterna.gpu;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.jspecify.annotations.Nullable;

/**
 * Target execution phases matching {@code FeatureRenderDispatcher.PreparedFrame}.
 */
public enum GpuPassPhase {
   SOLID,
   WATER_MASK,
   TRANSLUCENT,
   OIT,
   OUTLINE;

   public int bit() {
      return 1 << this.ordinal();
   }

   /**
    * Classifies a {@link RenderType} into its target GPU render phase, or {@code null} if
    * per-frame quad sorting is still required under classic transparency.
    */
   public static @Nullable GpuPassPhase classify(RenderType renderType, boolean useImprovedTransparency) {
      if (renderType == RenderTypes.waterMask()) {
         return WATER_MASK;
      }
      if (renderType.isOutline()) {
         return OUTLINE;
      }
      if (!renderType.forceSolidModelPhase() && renderType.hasBlending()) {
         if (useImprovedTransparency && ((RenderTypePrepareAccess)(Object)renderType).aeterna$hasOit()) {
            return OIT;
         }
         if (!useImprovedTransparency && renderType.sortOnUpload()) {
            String name = ((RenderTypePrepareAccess)(Object)renderType).aeterna$name();
            if (!"entity_translucent".equals(name) && !"eyes".equals(name) && !"item_translucent".equals(name)) {
               return null;
            }
         }
         return TRANSLUCENT;
      }
      return SOLID;
   }
}
