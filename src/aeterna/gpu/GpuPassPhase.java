package io.github.aeterna.gpu;

import net.minecraft.client.renderer.rendertype.*;
import org.jspecify.annotations.Nullable;

// Phases mirror FeatureRenderDispatcher.PreparedFrame.
public enum GpuPassPhase {
   SOLID, WATER_MASK, TRANSLUCENT, OIT, OUTLINE;

   public int bit() { return 1 << this.ordinal(); }

   // null -> still needs per-frame quad sort (classic transparency).
   public static @Nullable GpuPassPhase classify(RenderType renderType, boolean useImprovedTransparency) {
      if (renderType == RenderTypes.waterMask()) return WATER_MASK;
      if (renderType.isOutline()) return OUTLINE;
      if (!renderType.forceSolidModelPhase() && renderType.hasBlending()) {
         RenderTypePrepareAccess access = (RenderTypePrepareAccess)(Object)renderType;
         if (useImprovedTransparency && access.aeterna$hasOit()) return OIT;
         if (!useImprovedTransparency && renderType.sortOnUpload()) {
            String name = access.aeterna$name();
            if (!"entity_translucent".equals(name) && !"eyes".equals(name) && !"item_translucent".equals(name)) {
               return null;
            }
         }
         return TRANSLUCENT;
      }
      return SOLID;
   }
}
