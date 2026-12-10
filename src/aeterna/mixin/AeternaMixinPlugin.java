package io.github.aeterna.mixin;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

// Disables mixins fully superseded by installed perf mods (e.g. Polydium) at classload; avoids MixinExtras lambda bridge overhead on hot paths.
public final class AeternaMixinPlugin implements IMixinConfigPlugin {
   private static final boolean HAS_POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");
   // Sodium mixins apply only inside the version range they were checked against (MixinGate.SODIUM_RANGE)
   private static final boolean HAS_SODIUM = io.github.aeterna.MixinGate.sodiumOk();
   private static final boolean HAS_SODIUM_EXTRA = FabricLoader.getInstance().isModLoaded("sodium-extra");
   private static final boolean HAS_IMMEDIATELYFAST = FabricLoader.getInstance().isModLoaded("immediatelyfast");
   private static final boolean POLYDIUM_TEXT_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/client/perf/PreparedTextCache.class");
   private static final boolean POLYDIUM_ENTITY_RENDERER_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/mixin/client/perf/MixinEntityRendererCache.class");
   private static final boolean POLYDIUM_PRESENT_THREAD = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/client/perf/PresentThread.class");

   private static boolean hasResource(String resourcePath) {
      ClassLoader cl = AeternaMixinPlugin.class.getClassLoader();
      return cl != null && cl.getResource(resourcePath) != null;
   }

   @Override
   public void onLoad(String mixinPackage) {
   }

   @Override
   public String getRefMapperConfig() {
      return null;
   }

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      if (POLYDIUM_TEXT_CACHE && ("io.github.aeterna.mixin.GuiTextRenderStateMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.StringSplitterWidthMixin".equals(mixinClassName))) {
         return false;
      }
      if (POLYDIUM_ENTITY_RENDERER_CACHE && "io.github.aeterna.mixin.EntityRenderDispatcherWrapMixin".equals(mixinClassName)) {
         return false;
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

   @Override
   public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
   }

   @Override
   public List<String> getMixins() {
      return null;
   }

   @Override
   public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }

   @Override
   public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }
}
