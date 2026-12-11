package io.github.aeterna.gpu;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;

/**
 * P01 step 1: each texture's alpha, measured from its pixels when it is uploaded (ReloadableTexture.doLoad, DynamicTexture.upload),
 * as the largest alpha value below 255 present (-1 = every pixel opaque). A sorted translucent draw whose texture's non-opaque pixels
 * are all discarded by the pipeline's ALPHA_CUTOUT writes only opaque fragments, which is the first condition for its order not to
 * matter (TranslucentOrderStats). Measured, never guessed; UNKNOWN until a texture's pixels were seen.
 */
public final class TextureAlpha {
   public static final int UNKNOWN = Integer.MIN_VALUE;
   public static final int OPAQUE = -1;

   /** AbstractTexture duck (TextureAlphaMixin). */
   public interface Holder {
      int aeterna$alphaMaxBelowOpaque();

      void aeterna$setAlphaMaxBelowOpaque(int value);
   }

   // bumped whenever any texture's measurement changes: render types re-derive their class
   public static int epoch = 1;
   public static long scans;
   public static long scannedPixels;
   public static long scanNsTotal;
   public static long unscannable;
   // epoch bumps from a texture's sampler being replaced (ReloadableTexture.setSampler, TextureAtlas.upload) or a path being
   // re-registered / released (TextureManager.register / release): the sampler the class read, or the texture behind a path, changed
   public static long samplerBumps;
   public static long registryBumps;

   public static void onSamplerChanged() {
      epoch++;
      samplerBumps++;
   }

   public static void onRegistryChanged() {
      epoch++;
      registryBumps++;
   }

   private TextureAlpha() {
   }

   public static void measure(Object texture, NativeImage image) {
      if (!(texture instanceof Holder h)) {
         return;
      }
      int v;
      if (image == null || image.isClosed()) {
         unscannable++;
         v = UNKNOWN;
      } else {
         long t0 = System.nanoTime();
         NativeImage.Format f = image.format();
         v = f.hasAlpha() ? maxBelowOpaque(image.getPixelBytes(), f.components(), f.alphaOffset() / 8) : OPAQUE;
         scans++;
         scannedPixels += (long)image.getWidth() * image.getHeight();
         scanNsTotal += System.nanoTime() - t0;
      }
      if (h.aeterna$alphaMaxBelowOpaque() != v) {
         h.aeterna$setAlphaMaxBelowOpaque(v);
         epoch++;
      }
   }

   /** Largest alpha byte below 255 in a packed pixel buffer, or OPAQUE. */
   static int maxBelowOpaque(ByteBuffer pixels, int bytesPerPixel, int alphaByte) {
      int max = OPAQUE;
      for (int i = alphaByte, n = pixels.limit(); i < n; i += bytesPerPixel) {
         int a = pixels.get(i) & 0xFF;
         if (a != 255 && a > max) {
            max = a;
            if (max == 254) {
               break;
            }
         }
      }
      return max;
   }

   /** Shader semantics: a fragment survives ALPHA_CUTOUT iff alpha / 255 >= cutout (entity.fsh: discard if color.a < ALPHA_CUTOUT). */
   public static boolean allNonOpaqueDiscarded(int maxBelowOpaque, float cutout) {
      return maxBelowOpaque == OPAQUE || maxBelowOpaque >= 0 && (float)maxBelowOpaque / 255.0F < cutout;
   }

   public static String json() {
      return "\"epoch\": " + epoch + ", \"scans\": " + scans + ", \"scannedPixels\": " + scannedPixels + ", \"scanUsTotal\": " + scanNsTotal / 1000L
         + ", \"unscannable\": " + unscannable;
   }
}
