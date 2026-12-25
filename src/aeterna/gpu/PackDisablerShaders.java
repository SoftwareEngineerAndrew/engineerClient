package io.github.aeterna.gpu;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import io.github.aeterna.mixin.PipelineCacheShaderSourceAccessor;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps both vanilla and Hypixel compiled GPU pipelines for Pack Disabler's {@code TEXT_SHADER} and
 * {@code ITEM_SHADER} rules resident across reloads so toggling Pack Disabler or Vanilla Item Shader
 * swaps compiled pipeline handles inside the active {@link PipelineCache} with zero resource reload.
 *
 * <p>Ownership contract: whichever variant is currently installed in {@code currentCache} is owned by
 * {@code currentCache} (and closed when the next reload closes {@code oldCache}); the inactive variant
 * stays owned here and is closed right before installing the next reload or on {@code ShaderManager.close()}.
 */
public final class PackDisablerShaders {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   public static final int RULE_TEXT_BIT = 1;
   public static final int RULE_TOOLTIP_BIT = 2;
   public static final int RULE_ITEM_BIT = 4;

   public record AltGroup(boolean altIsHypixel, Map<ShaderType, Map<Identifier, String>> shadersByType) {
   }

   private static final class GroupState {
      final String name;
      final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> vanilla = new IdentityHashMap<>();
      final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> hypixel = new IdentityHashMap<>();
      boolean activeVanilla;
      boolean hasPackOverride;
      boolean ready;
      long vanillaFrames;
      long hypixelFrames;

      GroupState(String name) {
         this.name = name;
      }

      void closeInactiveAndClear() {
         IdentityHashMap<RenderPipeline, CompiledRenderPipeline> inactive = this.activeVanilla ? this.hypixel : this.vanilla;
         for (CompiledRenderPipeline c : inactive.values()) {
            if (c != null) {
               c.close();
            }
         }
         this.vanilla.clear();
         this.hypixel.clear();
         this.ready = false;
         this.hasPackOverride = false;
      }

      IdentityHashMap<RenderPipeline, CompiledRenderPipeline> target(boolean wantVanilla) {
         return wantVanilla ? this.vanilla : this.hypixel;
      }

      String activeVariantName() {
         if (!this.hasPackOverride) {
            return "standard";
         }
         return this.activeVanilla ? "vanilla" : "hypixel";
      }
   }

   private static final GroupState TEXT = new GroupState("text");
   private static final GroupState ITEM = new GroupState("item");

   private static @Nullable PipelineCache currentCache;
   private static boolean tooltipUsesAlt;
   private static boolean hasTooltipPackOverride;
   private static long switches;
   private static long loggedFrames;
   private static int traceFramesRemaining;

   private PackDisablerShaders() {
   }

   public static boolean isGroupReady(int ruleBit) {
      if (ruleBit == RULE_TEXT_BIT) {
         return TEXT.ready;
      }
      if (ruleBit == RULE_ITEM_BIT) {
         return ITEM.ready;
      }
      return false;
   }

   public static void updateTooltipState(boolean packHasTooltipOverride, boolean usesAlt) {
      hasTooltipPackOverride = packHasTooltipOverride;
      tooltipUsesAlt = usesAlt;
   }

   public static void closeInactive(boolean clearCache) {
      TEXT.closeInactiveAndClear();
      ITEM.closeInactiveAndClear();
      if (clearCache) {
         currentCache = null;
      }
   }

   /**
    * Called from {@code ShaderManager.apply} right before {@code RenderSystem.setCurrentPipelineCache(nextCache)}.
    * Previous reload's {@code closeInactive()} must already have run at {@code apply} HEAD.
    */
   public static void onReloadCache(
      @Nullable PipelineCache nextCache,
      int wantMask,
      @Nullable AltGroup textAlt,
      @Nullable AltGroup itemAlt
   ) {
      currentCache = nextCache;
      if (nextCache == null) {
         return;
      }
      PipelineCacheShaderSourceAccessor acc = (PipelineCacheShaderSourceAccessor)(Object)nextCache;
      GpuDevice device = acc.aeterna$device();
      ShaderSource liveSource = acc.aeterna$shaderSource();
      Map<RenderPipeline, CompiledRenderPipeline> compiled = acc.aeterna$compiled();

      List<RenderPipeline> textPipelines = collectGroupPipelines(true);
      List<RenderPipeline> itemPipelines = collectGroupPipelines(false);

      populateGroupOnReload(TEXT, textPipelines, device, liveSource, compiled, textAlt, TwinShaders.Kind.TEXT);
      populateGroupOnReload(ITEM, itemPipelines, device, liveSource, compiled, itemAlt, TwinShaders.Kind.ITEM);

      applyWantedInternal(wantMask, nextCache, "reload");
   }

   /**
    * Swaps active text and item pipeline handles in-place with zero resource reload.
    */
   public static void applyWanted(int wantMask) {
      PipelineCache cache = currentCache;
      if (cache == null) {
         return;
      }
      boolean swapped = applyWantedInternal(wantMask, cache, "toggle");
      if (swapped) {
         switches++;
         RetainedPipelines.refreshCompiledTwins(((PipelineCacheShaderSourceAccessor)(Object)cache).aeterna$compiled());
         RetainedTextEngine.onPipelinesReloaded();
      }
   }

   private static boolean applyWantedInternal(int wantMask, PipelineCache cache, String reason) {
      boolean changed = false;
      boolean wantTextVanilla = (wantMask & RULE_TEXT_BIT) != 0;
      if (TEXT.ready && TEXT.activeVanilla != wantTextVanilla) {
         for (Map.Entry<RenderPipeline, CompiledRenderPipeline> e : TEXT.target(wantTextVanilla).entrySet()) {
            cache.insert(e.getKey(), e.getValue());
         }
         TEXT.activeVanilla = wantTextVanilla;
         changed = true;
      }
      boolean wantItemVanilla = (wantMask & RULE_ITEM_BIT) != 0;
      if (ITEM.ready && ITEM.activeVanilla != wantItemVanilla) {
         for (Map.Entry<RenderPipeline, CompiledRenderPipeline> e : ITEM.target(wantItemVanilla).entrySet()) {
            cache.insert(e.getKey(), e.getValue());
         }
         ITEM.activeVanilla = wantItemVanilla;
         changed = true;
      }
      if (changed || "reload".equals(reason)) {
         if (TEXT.hasPackOverride || ITEM.hasPackOverride || hasTooltipPackOverride) {
            traceFramesRemaining = 3;
            if (io.github.aeterna.Tunables.devLogging) {
               LOG.info("[PackDisabler][PIPELINE] reason={} text={} ({}) item={} ({}) tooltip={}",
                  reason,
                  TEXT.activeVariantName(), TEXT.ready ? "instant" : "reloadOnly",
                  ITEM.activeVariantName(), ITEM.ready ? "instant" : "reloadOnly",
                  tooltipVariantName());
            }
         }
      }
      return changed;
   }

   public static void onFrameRendered() {
      if (!TEXT.hasPackOverride && !ITEM.hasPackOverride) {
         return;
      }
      loggedFrames++;
      if (TEXT.hasPackOverride) {
         if (TEXT.activeVanilla) {
            TEXT.vanillaFrames++;
         } else {
            TEXT.hypixelFrames++;
         }
      }
      if (ITEM.hasPackOverride) {
         if (ITEM.activeVanilla) {
            ITEM.vanillaFrames++;
         } else {
            ITEM.hypixelFrames++;
         }
      }
      if (traceFramesRemaining > 0) {
         traceFramesRemaining--;
         if (io.github.aeterna.Tunables.devLogging) {
            LOG.info("[PackDisabler][FRAME] frame={} text={} item={} tooltip={}",
               loggedFrames, TEXT.activeVariantName(), ITEM.activeVariantName(), tooltipVariantName());
         }
      }
   }

   private static String tooltipVariantName() {
      if (!hasTooltipPackOverride) {
         return "standard";
      }
      // When alt sprite is active, the opposite of loaded primary is drawn, handled identically by TooltipStyleMixin.
      return tooltipUsesAlt ? "alt-sprite" : "primary-sprite";
   }

   private static void populateGroupOnReload(
      GroupState group,
      List<RenderPipeline> pipelines,
      GpuDevice device,
      ShaderSource liveSource,
      Map<RenderPipeline, CompiledRenderPipeline> liveCompiled,
      @Nullable AltGroup alt,
      TwinShaders.Kind twinKind
   ) {
      if (alt == null) {
         group.hasPackOverride = false;
         group.ready = false;
         group.activeVanilla = true;
         return;
      }
      group.hasPackOverride = true;
      boolean liveIsVanilla = alt.altIsHypixel();
      group.activeVanilla = liveIsVanilla;

      IdentityHashMap<RenderPipeline, CompiledRenderPipeline> liveTarget = group.target(liveIsVanilla);
      IdentityHashMap<RenderPipeline, CompiledRenderPipeline> altTarget = group.target(!liveIsVanilla);

      List<RenderPipeline> toCompile = new ArrayList<>(pipelines.size());
      for (RenderPipeline p : pipelines) {
         CompiledRenderPipeline c = liveCompiled.get(p);
         if (c != null) {
            liveTarget.put(p, c);
            toCompile.add(p);
         }
      }
      if (toCompile.isEmpty()) {
         group.ready = false;
         return;
      }

      AltShaderSource altSource = new AltShaderSource(liveSource, alt.shadersByType(), twinKind);
      List<CompletableFuture<CompiledRenderPipeline.Pending>> futures = new ArrayList<>(toCompile.size());
      for (RenderPipeline p : toCompile) {
         futures.add(device.compilePipeline(p, altSource, Util.backgroundExecutor()));
      }
      boolean ok = true;
      for (int i = 0; i < toCompile.size(); i++) {
         RenderPipeline p = toCompile.get(i);
         CompiledRenderPipeline c = null;
         try {
            CompiledRenderPipeline.Pending pending = futures.get(i).join();
            c = pending == null ? null : pending.finishCompile();
         } catch (Throwable t) {
            LOG.warn("[PackDisabler][SHADER_COMPILE] group={} pipeline={} failed: {}", group.name, p.getLocation(), t.toString());
         }
         if (c != null) {
            altTarget.put(p, c);
         } else {
            // Only a non-twin vanilla pipeline failing makes dual-pipeline switching unsafe; a twin failure just falls back to CPU path.
            if (!isTwinPipeline(p)) {
               ok = false;
            }
         }
      }
      if (!ok) {
         for (CompiledRenderPipeline c : altTarget.values()) {
            if (c != null) {
               c.close();
            }
         }
         altTarget.clear();
         liveTarget.clear();
         group.ready = false;
         return;
      }
      group.ready = true;
   }

   private static boolean isTwinPipeline(RenderPipeline p) {
      Identifier vsh = p.getShaders().get(ShaderType.VERTEX);
      return TwinShaders.Kind.ofTwin(vsh) != null;
   }

   private static List<RenderPipeline> collectGroupPipelines(boolean text) {
      Set<RenderPipeline> set = new LinkedHashSet<>();
      addMatching(set, RenderPipelines.requiredPipelines(), text);
      addMatching(set, RenderPipelines.optionalPipelines(), text);
      addMatching(set, RetainedPipelines.twinsView().values(), text);
      return new ArrayList<>(set);
   }

   private static void addMatching(Set<RenderPipeline> out, Iterable<RenderPipeline> src, boolean text) {
      for (RenderPipeline p : src) {
         if (p != null && matchesGroup(p, text)) {
            out.add(p);
         }
      }
   }

   public static boolean matchesGroup(RenderPipeline p, boolean text) {
      Identifier vsh = p.getShaders().get(ShaderType.VERTEX);
      Identifier fsh = p.getShaders().get(ShaderType.FRAGMENT);
      if (text) {
         return TwinShaders.Kind.TEXT.twin.equals(vsh) || isTextShaderId(vsh) || isTextShaderId(fsh);
      }
      return TwinShaders.Kind.ITEM.twin.equals(vsh) || isItemShaderId(vsh) || isItemShaderId(fsh);
   }

   private static boolean isTextShaderId(@Nullable Identifier id) {
      if (id == null || !"minecraft".equals(id.getNamespace())) {
         return false;
      }
      String path = id.getPath();
      return path.equals("core/text") || path.startsWith("core/text_") || path.startsWith("core/rendertype_text");
   }

   private static boolean isItemShaderId(@Nullable Identifier id) {
      if (id == null || !"minecraft".equals(id.getNamespace())) {
         return false;
      }
      String path = id.getPath();
      return path.equals("core/item") || path.startsWith("core/item_") || path.startsWith("core/rendertype_item");
   }

   /** Pure ShaderSource overlay serving alternate text/item sources + isolated twin derivation without mutating live status. */
   static final class AltShaderSource implements ShaderSource {
      private final ShaderSource delegate;
      private final Map<ShaderType, Map<Identifier, String>> overrides;
      private final TwinShaders.Kind kind;
      private final TwinShaders.@Nullable Result twinResult;

      AltShaderSource(ShaderSource delegate, Map<ShaderType, Map<Identifier, String>> overrides, TwinShaders.Kind kind) {
         this.delegate = delegate;
         this.overrides = overrides;
         this.kind = kind;
         String vsh = resolveBase(kind.vanilla, ShaderType.VERTEX);
         this.twinResult = vsh == null ? null : TwinShaders.transform(kind, vsh);
      }

      private @Nullable String resolveBase(Identifier id, ShaderType type) {
         Map<Identifier, String> byId = this.overrides.get(type);
         if (byId != null) {
            String hit = byId.get(id);
            if (hit != null) {
               return hit;
            }
         }
         return this.delegate.getShader(id, type);
      }

      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
         if (type == ShaderType.VERTEX && this.kind.twin.equals(id)) {
            return this.twinResult != null && this.twinResult.ok() ? this.twinResult.source() : null;
         }
         return resolveBase(id, type);
      }

      @Override
      public ShaderSource.CachedIncludeSource getInclude(Identifier id) {
         return this.delegate.getInclude(id);
      }

      @Override
      public void close() {
         // delegate belongs to the primary PipelineCache; closing here would free live includes early.
      }
   }

   public static String toJson() {
      return String.format(Locale.ROOT,
         "{\"switches\": %d, \"text\": {\"override\": %s, \"ready\": %s, \"variant\": \"%s\", \"vanillaFrames\": %d, \"hypixelFrames\": %d}, "
            + "\"item\": {\"override\": %s, \"ready\": %s, \"variant\": \"%s\", \"vanillaFrames\": %d, \"hypixelFrames\": %d}}",
         switches,
         TEXT.hasPackOverride, TEXT.ready, TEXT.activeVariantName(), TEXT.vanillaFrames, TEXT.hypixelFrames,
         ITEM.hasPackOverride, ITEM.ready, ITEM.activeVariantName(), ITEM.vanillaFrames, ITEM.hypixelFrames);
   }
}
