package io.github.aeterna.gpu;

import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.jspecify.annotations.Nullable;

// phases mirror FeatureRenderDispatcher.PreparedFrame
public enum GpuPassPhase {
   SOLID,
   WATER_MASK,
   TRANSLUCENT,
   OIT,
   OUTLINE,
   // PreparedFrame.executeSeeThrough (SubmitNodeStorage.seeThrough = Fabric SubmitRenderPhases.SEE_THROUGH_NAME_TAGS): color-only pass,
   // no depth attachment. Depth-ignoring overlays (old path: NoDepthSubmit there). Never returned by classify().
   SEE_THROUGH;

   public int bit() {
      return 1 << this.ordinal();
   }

   // null -> still needs per-frame quad sort (classic transparency)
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
