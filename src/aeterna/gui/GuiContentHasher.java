package io.github.aeterna.gui;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.mixin.GuiTextRenderStateAccessor;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSink;
import org.joml.Matrix3x2fc;
import org.jspecify.annotations.Nullable;

// Zero-alloc running content hash of everything queued into a retained-HUD capture state (fed by GuiRenderStateFlagMixin
// for each element vanilla actually accepts, in submission order, tagged with its stratum). Two captures with the same hash
// and no volatile element draw the same pixels, so the GPU flush (and the composite) can be skipped.
//
// Inputs per element: type, stratum, every field that reaches the vertices (record hashCode for GuiElementRenderState,
// text codepoints + styles + colours + pose for text, model identity + pose for items), and for every sampled texture its
// identity plus GpuTextureContentVersion (pixels changed in place). Anything whose pixels cannot be derived from those
// inputs marks the capture volatile (= always treated as changed, the pre-hash behaviour) with a counted reason.
public final class GuiContentHasher implements FormattedCharSink {
   public static final int VOL_OBFUSCATED = 0;
   public static final int VOL_ANIMATED_ITEM = 1;
   public static final int VOL_PICTURE_IN_PICTURE = 2;
   public static final int VOL_IDENTITY_HASH = 3;
   public static final int VOL_UNVERSIONED_TEXTURE = 4;
   public static final int VOL_UNKNOWN_AREA = 5;
   public static final int VOL_COUNT = 6;
   public static final String[] VOL_NAMES = {"obfuscatedText", "animatedItem", "pictureInPicture", "identityHashElement", "unversionedTexture", "unknownArea"};
   // elements seen per volatile reason (render thread)
   public static final long[] VOL_ELEMENTS = new long[VOL_COUNT];
   // texture writes seen by TextureContentVersionMixin (render thread)
   public static long textureWrites;
   // retained HUD not persistently bypassed: texture writes are versioned and the live GUI state is tracked. Off (engine /
   // HUD Caching off, Gnetum) the per-element and per-pass hooks return at once; RetainedHudCache drops every stored content
   // hash when it turns back on.
   public static boolean tracking = true;
   public static long elementsHashed;

   private static final long SEED = 0x6A09E667F3BCC909L;
   private static final int TYPE_ELEMENT = 0x10000;
   private static final int TYPE_TEXT = 0x20000;
   private static final int TYPE_ITEM = 0x30000;
   private static final int TYPE_PIP = 0x40000;
   private static final int TYPE_OTHER = 0x50000;

   // does the class derive hashCode from its content? (records, data classes, JOML...) identity-hashed elements may be
   // reused instances mutated in place, so their hash says nothing about their pixels.
   private static final ClassValue<Boolean> CONTENT_HASHED = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         try {
            return type.getMethod("hashCode").getDeclaringClass() != Object.class;
         } catch (ReflectiveOperationException | SecurityException e) {
            return Boolean.FALSE;
         }
      }
   };

   private long hash;
   private int elements;
   private int volatileMask;
   private int depthPipelines;
   private @Nullable RenderPipeline firstDepthPipeline;
   // text sink state
   private long textHash;
   private @Nullable Style lastStyle;
   private long lastStyleHash;

   public void begin() {
      this.hash = SEED;
      this.elements = 0;
      this.volatileMask = 0;
      this.depthPipelines = 0;
      this.firstDepthPipeline = null;
      this.lastStyle = null;
   }

   public long hash() {
      return mix(this.hash, this.elements);
   }

   public boolean isVolatile() {
      return this.volatileMask != 0;
   }

   public int volatileMask() {
      return this.volatileMask;
   }

   public int elements() {
      return this.elements;
   }

   public int depthPipelines() {
      return this.depthPipelines;
   }

   public @Nullable RenderPipeline firstDepthPipeline() {
      return this.firstDepthPipeline;
   }

   private void markVolatile(int reason) {
      this.volatileMask |= 1 << reason;
      VOL_ELEMENTS[reason]++;
   }

   public void add(ScreenArea area, int stratum) {
      this.elements++;
      elementsHashed++;
      long h = this.hash;
      if (area instanceof GuiTextRenderState text) {
         h = this.hashText(mix(h, TYPE_TEXT ^ stratum), text);
      } else if (area instanceof GuiItemRenderState item) {
         h = this.hashItem(mix(h, TYPE_ITEM ^ stratum), item);
      } else if (area instanceof GuiElementRenderState element) {
         h = this.hashElement(mix(h, TYPE_ELEMENT ^ stratum), element);
      } else if (area instanceof PictureInPictureRenderState pip) {
         h = mix(h, TYPE_PIP ^ stratum);
         if (pip instanceof ContentHashedPip keyed) {
            h = hashPip(h, pip, keyed);
         } else {
            // rendered at flush time into its own texture from (often mutable, identity-hashed) entity/model states
            this.markVolatile(VOL_PICTURE_IN_PICTURE);
            h = mix(h, System.identityHashCode(area));
         }
      } else {
         this.markVolatile(VOL_UNKNOWN_AREA);
         h = mix(mix(h, TYPE_OTHER ^ stratum), System.identityHashCode(area));
      }
      this.hash = h;
   }

   // Elements queued directly into the current node (addBlitToCurrentLayer / addGlyphToCurrentLayer) at extraction time.
   public void addDirect(GuiElementRenderState element, int stratum) {
      this.elements++;
      elementsHashed++;
      this.hash = this.hashElement(mix(this.hash, (TYPE_ELEMENT + 1) ^ stratum), element);
   }

   private long hashElement(long h, GuiElementRenderState e) {
      Class<?> type = e.getClass();
      h = mix(h, System.identityHashCode(type));
      if (!CONTENT_HASHED.get(type)) {
         this.markVolatile(VOL_IDENTITY_HASH);
      }
      h = mix(h, e.hashCode());
      RenderPipeline pipeline = e.pipeline();
      if (pipeline != null) {
         h = mix(h, System.identityHashCode(pipeline));
         if (pipeline.wantsDepthTexture()) {
            if (this.depthPipelines++ == 0) {
               this.firstDepthPipeline = pipeline;
            }
         }
      }
      TextureSetup ts = e.textureSetup();
      if (ts != null) {
         h = this.mixView(h, ts.texure0());
         h = this.mixView(h, ts.texure1());
         h = this.mixView(h, ts.texure2());
      }
      return h;
   }

   private long mixView(long h, @Nullable GpuTextureView view) {
      if (view == null) {
         return mix(h, 0);
      }
      h = mix(h, System.identityHashCode(view));
      GpuTexture texture = view.texture();
      if (texture instanceof GpuTextureContentVersion v) {
         return mix(mix(h, System.identityHashCode(texture)), v.aeterna$contentVersion());
      }
      this.markVolatile(VOL_UNVERSIONED_TEXTURE);
      return h;
   }

   private static long hashPip(long h, PictureInPictureRenderState pip, ContentHashedPip keyed) {
      h = mix(h, System.identityHashCode(pip.getClass()));
      h = mix(h, keyed.pipContentHash());
      h = mix(h, pip.x0());
      h = mix(h, pip.y0());
      h = mix(h, pip.x1());
      h = mix(h, pip.y1());
      h = mix(h, Float.floatToRawIntBits(pip.scale()));
      h = mix(h, poseHash(pip.pose()));
      return mix(h, rectHash(pip.scissorArea()));
   }

   private long hashItem(long h, GuiItemRenderState item) {
      h = mix(h, item.x());
      h = mix(h, item.y());
      h = mix(h, poseHash(item.pose()));
      h = mix(h, rectHash(item.scissorArea()));
      TrackingItemStackRenderState state = item.itemStackRenderState();
      if (state == null) {
         return mix(h, 0);
      }
      if (state.isAnimated()) {
         // animated textures / glint are redrawn into the atlas every frame
         this.markVolatile(VOL_ANIMATED_ITEM);
      }
      Object identity = state.getModelIdentity();
      if (identity instanceof List<?> list) {
         int n = list.size();
         h = mix(h, n);
         for (int i = 0; i < n; i++) {
            Object part = list.get(i);
            h = mix(h, part == null ? 0 : part.hashCode());
         }
      } else {
         h = mix(h, identity == null ? 0 : identity.hashCode());
      }
      return h;
   }

   private long hashText(long h, GuiTextRenderState text) {
      GuiTextRenderStateAccessor acc = (GuiTextRenderStateAccessor)(Object)text;
      h = mix(h, System.identityHashCode(acc.aeterna$font()));
      h = mix(h, acc.aeterna$x());
      h = mix(h, acc.aeterna$y());
      h = mix(h, acc.aeterna$color());
      h = mix(h, acc.aeterna$backgroundColor());
      h = mix(h, (acc.aeterna$dropShadow() ? 1 : 0) | (acc.aeterna$includeEmpty() ? 2 : 0));
      h = mix(h, poseHash(text.pose));
      h = mix(h, rectHash(text.scissor));
      this.textHash = h;
      net.minecraft.util.FormattedCharSequence seq = acc.aeterna$text();
      if (seq != null) {
         seq.accept(this);
      }
      return this.textHash;
   }

   @Override
   public boolean accept(int index, Style style, int codepoint) {
      if (style != this.lastStyle) {
         this.lastStyle = style;
         this.lastStyleHash = styleHash(style);
         if (style != null && style.isObfuscated()) {
            // obfuscated glyphs are re-rolled whenever the text is prepared
            this.markVolatile(VOL_OBFUSCATED);
         }
      }
      this.textHash = mix(mix(this.textHash, codepoint), this.lastStyleHash);
      return true;
   }

   private static long styleHash(@Nullable Style s) {
      if (s == null) {
         return 0L;
      }
      TextColor color = s.getColor();
      Integer shadow = s.getShadowColor();
      long h = mix(0x51ED27L, color == null ? -1 : color.getValue());
      h = mix(h, shadow == null ? 0x7F00_0000 : shadow.intValue());
      h = mix(h, (s.isBold() ? 1 : 0) | (s.isItalic() ? 2 : 0) | (s.isUnderlined() ? 4 : 0) | (s.isStrikethrough() ? 8 : 0)
         | (s.isObfuscated() ? 16 : 0));
      Object font = s.getFont();
      return mix(h, font == null ? 0 : font.hashCode());
   }

   private static int poseHash(@Nullable Matrix3x2fc pose) {
      if (pose == null) {
         return 0;
      }
      int h = Float.floatToIntBits(pose.m00());
      h = 31 * h + Float.floatToIntBits(pose.m01());
      h = 31 * h + Float.floatToIntBits(pose.m10());
      h = 31 * h + Float.floatToIntBits(pose.m11());
      h = 31 * h + Float.floatToIntBits(pose.m20());
      return 31 * h + Float.floatToIntBits(pose.m21());
   }

   private static int rectHash(@Nullable ScreenRectangle r) {
      return r == null ? 0 : r.hashCode();
   }

   // 64-bit multiply-rotate mix: order-sensitive, avalanches each 32-bit input across the word
   public static long mix(long h, long v) {
      h ^= v * 0x9E3779B97F4A7C15L;
      return Long.rotateLeft(h, 27) * 0x94D049BB133111EBL;
   }

   public static String volatileJson() {
      StringBuilder sb = new StringBuilder(160).append('{');
      for (int i = 0; i < VOL_COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(VOL_NAMES[i]).append("\": ").append(VOL_ELEMENTS[i]);
      }
      return sb.append(", \"elementsHashed\": ").append(elementsHashed).append(", \"textureWrites\": ").append(textureWrites).append('}').toString();
   }
}
