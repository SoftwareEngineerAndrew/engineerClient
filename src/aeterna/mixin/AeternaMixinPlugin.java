package io.github.aeterna.mixin;
import java.util.*; import net.fabricmc.loader.api.FabricLoader; import org.objectweb.asm.tree.ClassNode; import org.spongepowered.asm.mixin.extensibility.*;

public final class AeternaMixinPlugin implements IMixinConfigPlugin {
   private static final boolean HAS_POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");
   private static final boolean HAS_SODIUM = FabricLoader.getInstance().isModLoaded("sodium");
   private static final boolean HAS_SODIUM_EXTRA = FabricLoader.getInstance().isModLoaded("sodium-extra");
   private static final boolean POLYDIUM_TEXT_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/client/perf/PreparedTextCache.class");
   private static final boolean POLYDIUM_ENTITY_RENDERER_CACHE = HAS_POLYDIUM && hasResource("org/polyfrost/polydium/mixin/client/perf/MixinEntityRendererCache.class");

   private static boolean hasResource(String path) {
      ClassLoader cl = AeternaMixinPlugin.class.getClassLoader();
      return cl != null && cl.getResource(path) != null;
   }

   @Override public void onLoad(String pkg) {}
   @Override public String getRefMapperConfig() { return null; }
   @Override public void acceptTargets(Set<String> my, Set<String> other) {}
   @Override public List<String> getMixins() { return null; }
   @Override public void preApply(String tc, ClassNode cn, String mc, IMixinInfo mi) {}
   @Override public void postApply(String tc, ClassNode cn, String mc, IMixinInfo mi) {}

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      if (POLYDIUM_TEXT_CACHE && ("io.github.aeterna.mixin.GuiTextRenderStateMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.StringSplitterWidthMixin".equals(mixinClassName))) return false;
      if (POLYDIUM_ENTITY_RENDERER_CACHE && "io.github.aeterna.mixin.EntityRenderDispatcherWrapMixin".equals(mixinClassName)) return false;
      if ("io.github.aeterna.mixin.SodiumExtraFrameCounterMixin".equals(mixinClassName)) return HAS_SODIUM_EXTRA;
      if ("io.github.aeterna.mixin.SodiumMappedStagingMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumMappedBufferDeleteMixin".equals(mixinClassName)
            || "io.github.aeterna.mixin.SodiumWorldSwapMixin".equals(mixinClassName)) return HAS_SODIUM;
      return true;
   }
}
