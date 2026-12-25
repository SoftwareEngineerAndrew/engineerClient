package io.github.aeterna.mixin;

import io.github.aeterna.MixinAuditPlugin;
import io.github.aeterna.MixinGate;
import net.fabricmc.loader.api.FabricLoader;

// Disables mixins fully superseded by installed perf mods (e.g. Polydium) at classload; avoids MixinExtras lambda bridge overhead on hot paths.
// Applied handlers are audited by MixinAuditPlugin -> MixinGate; every gate decision is recorded as a [MIXIN][SKIPPED] line.
public final class AeternaMixinPlugin extends MixinAuditPlugin {
   private static final boolean HAS_POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");
   // Sodium mixins apply only inside the version range they were checked against (MixinGate.SODIUM_RANGE)
   private static final boolean HAS_SODIUM = MixinGate.sodiumOk();
   private static final boolean HAS_SODIUM_EXTRA = FabricLoader.getInstance().isModLoaded("sodium-extra");
   private static final boolean HAS_IMMEDIATELYFAST = FabricLoader.getInstance().isModLoaded("immediatelyfast");
   private static final boolean POLYDIUM_TEXT_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/client/perf/PreparedTextCache.class");
   private static final boolean POLYDIUM_ENTITY_RENDERER_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/mixin/client/perf/MixinEntityRendererCache.class");
   private static final boolean MORECULLING_SIGN_EMPTY = FabricLoader.getInstance().isModLoaded("moreculling")
      && hasResource("ca/fxco/moreculling/utils/CullingUtils.class");
   private static final boolean POLYDIUM_PRESENT_THREAD = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/client/perf/PresentThread.class");

   private static boolean hasResource(String resourcePath) {
      ClassLoader cl = AeternaMixinPlugin.class.getClassLoader();
      return cl != null && cl.getResource(resourcePath) != null;
   }

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      boolean apply = gate(mixinClassName);
      if (!apply) {
         MixinGate.skipped(mixinClassName, targetClassName, "polydiumTextCache=" + POLYDIUM_TEXT_CACHE + " polydiumEntityRendererCache="
            + POLYDIUM_ENTITY_RENDERER_CACHE + " polydiumPresentThread=" + POLYDIUM_PRESENT_THREAD + " sodiumInRange=" + HAS_SODIUM
            + " sodiumExtra=" + HAS_SODIUM_EXTRA + " immediatelyFast=" + HAS_IMMEDIATELYFAST + " moreCulling=" + MORECULLING_SIGN_EMPTY, false);
      }
      return apply;
   }

   private static boolean gate(String mixinClassName) {
      if (POLYDIUM_TEXT_CACHE && ("io.github.aeterna.mixin.GuiTextRenderStateMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.StringSplitterWidthMixin".equals(mixinClassName))) {
         return false;
      }
      if (POLYDIUM_ENTITY_RENDERER_CACHE && "io.github.aeterna.mixin.EntityRenderDispatcherWrapMixin".equals(mixinClassName)) {
         return false;
      }
      if ("io.github.aeterna.mixin.MoreCullingSignEmptyMixin".equals(mixinClassName)) {
         return MORECULLING_SIGN_EMPTY;
      }
      if ("io.github.aeterna.mixin.ProfPolydiumPresentThreadMixin".equals(mixinClassName)) {
         return POLYDIUM_PRESENT_THREAD;
      }
      if ("io.github.aeterna.mixin.SodiumExtraFrameCounterMixin".equals(mixinClassName)) {
         return HAS_SODIUM_EXTRA;
      }
      if ("io.github.aeterna.mixin.SodiumMappedStagingMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumMappedBufferDeleteMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumUniformBufferMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumWorldSwapMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.ProfSodiumPhasesMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.ProfSodiumReloadMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumBlockEntityFilterMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumTerrainMdiMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumBatchCommandsAccessor".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumIndirectBatchMixin".equals(mixinClassName)

            || "io.github.aeterna.mixin.SodiumIndirectRingPoolMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumArenaPoolMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumArenaTeardownMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumArenaBufferCloseMixin".equals(mixinClassName)) {
         return HAS_SODIUM;
      }
      if ("io.github.aeterna.mixin.RenderTypesTextSortMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.RenderTypeGroupReorderMixin".equals(mixinClassName)) {
         return !HAS_IMMEDIATELYFAST;
      }
      return true;
   }
}
