package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

/**
 * P01 step 1 (measurement only, nothing is routed): every quad-sorted entity draw the retained engine hands back to vanilla
 * (R_SORTED) counted by WHY its draw order could matter, judged per render type from the pipeline and the texture's measured alpha.
 * TEXTURE_OK = depth write + LEQUAL + an ALPHA_CUTOUT that discards every non-opaque texel: only opaque fragments, so order can only
 * change exact-depth ties. Still unproven per draw (step 2): vertex colour alpha (tinted / fading entities), the sampler's filtering
 * (linear filtering blends texels into partial alpha), and coplanar ties between quads.
 */
public final class TranslucentOrderStats {
   public static final String[] CLASSES = {"textureOk", "partialAlpha", "noCutout", "noDepthWrite", "otherDepthTest", "noSampler0", "unknownTexture", "linearFilter"};
   public static final int TEXTURE_OK = 0, PARTIAL_ALPHA = 1, NO_CUTOUT = 2, NO_DEPTH_WRITE = 3, OTHER_DEPTH_TEST = 4, NO_SAMPLER0 = 5,
      UNKNOWN_TEXTURE = 6, LINEAR_FILTER = 7;
   public static final long[] DRAWS = new long[CLASSES.length];
   public static long classified;
   private static int logged;
   // Un-memoized RenderTypes (e.g. RenderTypes.energySwirl, breezeWind) allocate a fresh RenderType instance every draw,
   // so per-instance previous class is always -1. Deduplicate logs by (pipeline, texture) -> last logged class, bounded per pipeline.
   static final int MAX_LOGGED_TEXTURES_PER_PIPELINE = 256;
   private static final IdentityHashMap<RenderPipeline, HashMap<Identifier, Integer>> LOGGED_CLASS = new IdentityHashMap<>();

   /** RenderType duck (RenderTypeOrderClassMixin): class cached per TextureAlpha.epoch. */
   public interface Holder {
      int aeterna$orderClassEpoch();

      int aeterna$orderClass();

      void aeterna$setOrderClass(int epoch, int cls);

      Map<String, ?> aeterna$textureBindings();
   }

   /** RenderSetup$TextureBinding record (TextureBindingAccessor). */
   public interface BindingAccess {
      Identifier aeterna$location();

      Object aeterna$sampler();
   }

   private TranslucentOrderStats() {
   }

   /** One R_SORTED draw. Render thread. */
   public static void sorted(RenderType rt) {
      Holder h = (Holder)rt;
      int e = TextureAlpha.epoch;
      int cls;
      if (h.aeterna$orderClassEpoch() == e) {
         cls = h.aeterna$orderClass();
      } else {
         // epoch 0 = never classified
         cls = classify(rt, h.aeterna$orderClassEpoch() == 0 ? -1 : h.aeterna$orderClass());
         h.aeterna$setOrderClass(e, cls);
      }
      DRAWS[cls]++;
   }

   static int classify(RenderType rt) {
      return classify(rt, -1);
   }

   /** previous = the class this render type had (-1 = none): logged only when it changes (a new skin texture re-derives every one). */
   static int classify(RenderType rt, int previous) {
      classified++;
      RenderPipeline p = rt.pipeline();
      DepthStencilState d = p.getDepthStencilState();
      int cls;
      Identifier loc = null;
      boolean hasLoc = false;
      int alpha = TextureAlpha.UNKNOWN;
      if (d == null || !d.writeDepth()) {
         cls = NO_DEPTH_WRITE;
      } else if (d.depthTest() != CompareOp.LESS_THAN_OR_EQUAL) {
         cls = OTHER_DEPTH_TEST;
      } else {
         String cut = p.getShaderDefines().values().get("ALPHA_CUTOUT");
         Object binding = ((Holder)rt).aeterna$textureBindings().get("Sampler0");
         if (cut == null) {
            cls = NO_CUTOUT;
         } else if (!(binding instanceof BindingAccess b)) {
            cls = NO_SAMPLER0;
         } else {
            loc = b.aeterna$location();
            hasLoc = true;
            Object tex = ((io.github.aeterna.mixin.TextureManagerByPathAccessor)Minecraft.getInstance().getTextureManager()).aeterna$byPath().get(loc);
            alpha = tex instanceof TextureAlpha.Holder th ? th.aeterna$alphaMaxBelowOpaque() : TextureAlpha.UNKNOWN;
            if (alpha == TextureAlpha.UNKNOWN) {
               cls = UNKNOWN_TEXTURE;
            } else if (!TextureAlpha.allNonOpaqueDiscarded(alpha, Float.parseFloat(cut))) {
               cls = PARTIAL_ALPHA;
            } else if (sampler(b, tex) instanceof com.mojang.renderpearl.api.textures.GpuSampler gs
               && (gs.getMinFilter() != com.mojang.renderpearl.api.textures.FilterMode.NEAREST || gs.getMagFilter() != com.mojang.renderpearl.api.textures.FilterMode.NEAREST)) {
               cls = LINEAR_FILTER;
            } else {
               cls = TEXTURE_OK;
            }
         }
      }
      if (io.github.aeterna.Tunables.devLogging && cls != previous && shouldLog(p, loc, cls)) {
         logged++;
         String texName = hasLoc ? (loc == null ? "null" : loc.toString()) : "-";
         io.github.aeterna.Aeterna.LOG.info("[P01][ORDER_CLASS] rt={} class={} texture={} maxAlphaBelowOpaque={}", rt, CLASSES[cls], texName,
            alpha == TextureAlpha.UNKNOWN ? "unknown" : alpha);
      }
      return cls;
   }

   /** Deduplicates [P01][ORDER_CLASS] across un-memoized RenderType instances (render thread only). */
   static boolean shouldLog(RenderPipeline p, Identifier loc, int cls) {
      HashMap<Identifier, Integer> byTex = LOGGED_CLASS.get(p);
      if (byTex == null) {
         byTex = new HashMap<>();
         LOGGED_CLASS.put(p, byTex);
      }
      Integer prev = byTex.get(loc);
      if (prev != null) {
         if (prev == cls) {
            return false;
         }
         byTex.put(loc, cls);
         return true;
      }
      if (byTex.size() >= MAX_LOGGED_TEXTURES_PER_PIPELINE) {
         return false;
      }
      byTex.put(loc, cls);
      return true;
   }

   static void resetLoggedForTest() {
      LOGGED_CLASS.clear();
   }

   /**
    * The sampler the draw uses, as RenderSetup.prepareTextures picks it: the binding's supplier, and when that yields null (the
    * 2-argument withTexture: 51 of 52 RenderTypes bindings) the texture's own, which ReloadableTexture.setSampler sets from its
    * mcmeta (blur / clamp). A replaced sampler bumps TextureAlpha.epoch (TextureSamplerEpochMixin).
    */
   static Object sampler(BindingAccess b, Object tex) {
      Object s = b.aeterna$sampler() instanceof java.util.function.Supplier<?> sup ? sup.get() : null;
      if (s == null && tex instanceof net.minecraft.client.renderer.texture.AbstractTexture t) {
         s = t.getSampler();
      }
      return s;
   }

   public static long[] counters() {
      long[] c = new long[CLASSES.length + 1];
      System.arraycopy(DRAWS, 0, c, 0, DRAWS.length);
      c[CLASSES.length] = classified;
      return c;
   }

   public static final String[] COUNTERS = counterNames();

   private static String[] counterNames() {
      String[] n = java.util.Arrays.copyOf(CLASSES, CLASSES.length + 1);
      n[CLASSES.length] = "classified";
      return n;
   }

   public static String json() {
      return String.format(Locale.ROOT, "%s", TextureAlpha.json());
   }
}
