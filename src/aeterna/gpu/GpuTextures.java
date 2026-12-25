package io.github.aeterna.gpu;

// Retained draws look up their textures while the frame is prepared (managers' prepareFrame), never inside a render pass:
// a lookup can load and upload a texture (after a resource reload, a new skin) and an upload with a pass open throws.
// Vanilla does the same in RenderType.prepare, called from FeatureRenderDispatcher.prepareFrame.
public final class GpuTextures {
   private static long frame;
   public static volatile long missed;

   private GpuTextures() {
   }

   // GameRenderer.render HEAD
   public static void newFrame() {
      frame++;
   }

   public static long frame() {
      return frame;
   }

   public static void resolve(RenderTypePrepareAccess access) {
      access.aeterna$resolveTextures(frame);
   }
}
