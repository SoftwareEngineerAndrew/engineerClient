package io.github.aeterna;

import io.github.aeterna.mixin.LivingEntityRendererAccess;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.entity.ArmorStandRenderer;
import net.minecraft.client.renderer.entity.BatRenderer;
import net.minecraft.client.renderer.entity.BlazeRenderer;
import net.minecraft.client.renderer.entity.EndermanRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.GiantMobRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.SkeletonRenderer;
import net.minecraft.client.renderer.entity.SpiderRenderer;
import net.minecraft.client.renderer.entity.WitherSkeletonRenderer;
import net.minecraft.client.renderer.entity.ZombieRenderer;
import net.minecraft.client.renderer.entity.layers.ArrowLayer;
import net.minecraft.client.renderer.entity.layers.BeeStingerLayer;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.client.renderer.entity.layers.CarriedBlockLayer;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.Deadmau5EarsLayer;
import net.minecraft.client.renderer.entity.layers.EnderEyesLayer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.ParrotOnShoulderLayer;
import net.minecraft.client.renderer.entity.layers.PlayerItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.layers.SpiderEyesLayer;
import net.minecraft.client.renderer.entity.layers.SpinAttackEffectLayer;
import net.minecraft.client.renderer.entity.layers.WingsLayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

// Which state fields a vanilla renderer's submit (renderer.submit, setupRotations, scale, getRenderType, every layer's submit;
// not Model.setupAnim, which runs again at prepare with the live state) provably never reads, so a state differing only there
// may replay last frame's submits. Proven per renderer from 26.3 bytecode by EntityEngineTest (submit read sets, layer guards,
// head/arm poses independent of age and walk). Only the exact vanilla renderer with exactly its vanilla layers and no foreign
// mixin on a submit-side method qualifies; anything else keeps the full key.
public final class SubmitProfile {
   static final int PLAIN = 0;
   static final int HUMANOID = 1;
   static final int AVATAR = 2;
   static final int ARMOR_STAND = 3;
   static final long NO_WIGGLE = Long.MIN_VALUE;

   static final Map<Class<?>, Integer> KINDS = Map.of(
      BlazeRenderer.class, PLAIN,
      BatRenderer.class, PLAIN,
      EndermanRenderer.class, PLAIN,
      SpiderRenderer.class, PLAIN,
      ZombieRenderer.class, HUMANOID,
      SkeletonRenderer.class, HUMANOID,
      WitherSkeletonRenderer.class, HUMANOID,
      GiantMobRenderer.class, HUMANOID,
      AvatarRenderer.class, AVATAR,
      ArmorStandRenderer.class, ARMOR_STAND
   );
   private static final Set<Class<?>> MOB = Set.of(CustomHeadLayer.class, HumanoidArmorLayer.class, ItemInHandLayer.class, WingsLayer.class);
   static final Map<Class<?>, Set<Class<?>>> LAYERS = Map.of(
      BlazeRenderer.class, Set.of(),
      BatRenderer.class, Set.of(),
      EndermanRenderer.class, Set.of(CarriedBlockLayer.class, EnderEyesLayer.class),
      SpiderRenderer.class, Set.of(SpiderEyesLayer.class),
      ZombieRenderer.class, MOB,
      SkeletonRenderer.class, MOB,
      WitherSkeletonRenderer.class, MOB,
      GiantMobRenderer.class, Set.of(HumanoidArmorLayer.class, ItemInHandLayer.class),
      AvatarRenderer.class, Set.of(ArrowLayer.class, BeeStingerLayer.class, CapeLayer.class, CustomHeadLayer.class, Deadmau5EarsLayer.class,
         HumanoidArmorLayer.class, ParrotOnShoulderLayer.class, PlayerItemInHandLayer.class, SpinAttackEffectLayer.class, WingsLayer.class),
      ArmorStandRenderer.class, Set.of(CustomHeadLayer.class, HumanoidArmorLayer.class, ItemInHandLayer.class, WingsLayer.class)
   );
   // methods the submit runs, per role; a foreign mixin touching one of them may read anything
   static final Set<String> RENDERER_PATH = Set.of("submit", "setupRotations", "scale", "getRenderType", "getTextureLocation", "isShaking",
      "isBodyVisible", "getModelTint", "getWhiteOverlayProgress", "getFlipDegrees", "shouldRenderLayers", "submitNameDisplay", "getOverlayCoords", "getModel");
   static final Set<String> MODEL_PATH = Set.of("setupAnim", "resetPose", "translateToHand", "translateToHead", "getHead", "getArm", "root");
   // Fabric API: forward to its ArmorRenderer registry / AllowCapeRender event (nothing registered for vanilla items in practice)
   static final Set<String> ALLOWED_FOREIGN = Set.of(
      "net.fabricmc.fabric.mixin.client.rendering.HumanoidArmorLayerMixin",
      "net.fabricmc.fabric.mixin.client.rendering.CapeLayerMixin"
   );
   private static final String[] OWN = {"io.github.aeterna.", "com.engineerclient.", "adm."};
   private static final ClassValue<Boolean> CLEAN_RENDERER = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         return clean(type, EntityRenderer.class, RENDERER_PATH);
      }
   };
   private static final ClassValue<Boolean> CLEAN_LAYER = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         return clean(type, RenderLayer.class, null);
      }
   };
   private static final ClassValue<Boolean> CLEAN_MODEL = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         return clean(type, Model.class, MODEL_PATH);
      }
   };

   final int kind;

   private SubmitProfile(int kind) {
      this.kind = kind;
   }

   private static final SubmitProfile[] BY_KIND = {new SubmitProfile(PLAIN), new SubmitProfile(HUMANOID), new SubmitProfile(AVATAR), new SubmitProfile(ARMOR_STAND)};

   // per renderer instance (renderers are rebuilt on resource reload); render thread only
   private static final java.util.WeakHashMap<EntityRenderer<?, ?>, Integer> CHECKED = new java.util.WeakHashMap<>();

   /** null = the full key (unknown renderer, extra / missing layers, a foreign mixin on the submit path). */
   static @Nullable SubmitProfile of(@Nullable EntityRenderer<?, ?> renderer) {
      if (renderer == null || !KINDS.containsKey(renderer.getClass())) {
         return null;
      }
      Integer known = CHECKED.get(renderer);
      if (known == null) {
         SubmitProfile p = check(renderer);
         known = p == null ? -1 : p.kind;
         CHECKED.put(renderer, known);
      }
      return known < 0 ? null : BY_KIND[known];
   }

   private static @Nullable SubmitProfile check(EntityRenderer<?, ?> renderer) {
      int kind = KINDS.get(renderer.getClass());
      Set<Class<?>> expected = LAYERS.get(renderer.getClass());
      List<RenderLayer<?, ?>> layers = ((LivingEntityRendererAccess)renderer).aeterna$layers();
      Set<Class<?>> seen = new HashSet<>();
      for (RenderLayer<?, ?> layer : layers) {
         if (!expected.contains(layer.getClass()) || !seen.add(layer.getClass()) || !CLEAN_LAYER.get(layer.getClass())) {
            LiveStateStats.profileRefused++;
            return null;
         }
      }
      if (seen.size() != expected.size() || !CLEAN_RENDERER.get(renderer.getClass()) || !modelsClean(renderer)) {
         LiveStateStats.profileRefused++;
         return null;
      }
      return BY_KIND[kind];
   }

   // every Model the renderer holds (adult / baby / small variants)
   private static boolean modelsClean(EntityRenderer<?, ?> renderer) {
      for (Class<?> c = renderer.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
         for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || !Model.class.isAssignableFrom(f.getType())) {
               continue;
            }
            try {
               f.setAccessible(true);
               Object model = f.get(renderer);
               if (model != null && !CLEAN_MODEL.get(model.getClass())) {
                  return false;
               }
            } catch (ReflectiveOperationException | RuntimeException e) {
               return false;
            }
         }
      }
      return true;
   }

   // no mixin from another mod on [type]..[top] touching a path method (null = any method)
   private static boolean clean(Class<?> type, Class<?> top, @Nullable Set<String> path) {
      try {
         for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            ClassInfo info = ClassInfo.fromCache(c.getName().replace('.', '/'));
            if (info != null) {
               for (IMixinInfo mixin : info.getAppliedMixins()) {
                  if (foreignOnPath(mixin, path)) {
                     if (io.github.aeterna.Tunables.devLogging) {
                        Aeterna.LOG.info("[ReplayGate][Profile] {} on {}: full key for {}", mixin.getClassName(), c.getSimpleName(), type.getSimpleName());
                     }
                     return false;
                  }
               }
            }
            if (c == top) {
               break;
            }
         }
         return true;
      } catch (Throwable e) {
         return false;
      }
   }

   static boolean foreignOnPath(IMixinInfo mixin, @Nullable Set<String> path) {
      return foreignOnPath(mixin, path, ALLOWED_FOREIGN);
   }

   private static boolean foreignOnPath(IMixinInfo mixin, @Nullable Set<String> path, Set<String> allowed) {
      String name = mixin.getClassName();
      for (String own : OWN) {
         if (name.startsWith(own)) {
            return false;
         }
      }
      if (allowed.contains(name)) {
         return false;
      }
      return touches(mixin.getClassNode(0), path);
   }

   /** First mixin of another mod (not in {@code allowed}) on internalName touching a path method; null = none. */
   public static @Nullable String foreignMixin(String internalName, Set<String> path, Set<String> allowed) {
      ClassInfo info = ClassInfo.fromCache(internalName);
      if (info == null) {
         return null;
      }
      for (IMixinInfo mixin : info.getAppliedMixins()) {
         if (foreignOnPath(mixin, path, allowed)) {
            return mixin.getClassName();
         }
      }
      return null;
   }

   /**
    * Methods a mixin class injects into or overrides, checked against the path (null = every method is on the path). An entry is a
    * name, or name + descriptor where another mod's new overload of the name must not count.
    */
   public static boolean touches(ClassNode node, @Nullable Set<String> path) {
      for (MethodNode m : node.methods) {
         if (m.name.equals("<init>") || m.name.equals("<clinit>")) {
            continue;
         }
         int visible = m.visibleAnnotations == null ? 0 : m.visibleAnnotations.size();
         int invisible = m.invisibleAnnotations == null ? 0 : m.invisibleAnnotations.size();
         if (visible + invisible == 0) {
            // an un-annotated instance method is merged as an override
            if ((m.access & org.objectweb.asm.Opcodes.ACC_STATIC) == 0 && onPath(path, m.name, m.desc)) {
               return true;
            }
            continue;
         }
         for (int k = 0; k < visible + invisible; k++) {
            AnnotationNode a = k < visible ? m.visibleAnnotations.get(k) : m.invisibleAnnotations.get(k - visible);
            if (a.desc.endsWith("/Overwrite;") && onPath(path, m.name, m.desc)) {
               return true;
            }
            if (a.values == null) {
               continue;
            }
            for (int i = 0; i + 1 < a.values.size(); i += 2) {
               if ("method".equals(a.values.get(i)) && a.values.get(i + 1) instanceof List<?> targets) {
                  for (Object t : targets) {
                     if (t instanceof String target && (onPath(path, targetName(target), targetDesc(target)) || targetName(target).equals("*"))) {
                        return true;
                     }
                  }
               }
            }
         }
      }
      return false;
   }

   // desc null (target without one) = any overload of the name
   static boolean onPath(@Nullable Set<String> path, String name, @Nullable String desc) {
      if (path == null || path.contains(name)) {
         return true;
      }
      if (desc != null) {
         return path.contains(name + desc);
      }
      for (String p : path) {
         if (p.startsWith(name + "(")) {
            return true;
         }
      }
      return false;
   }

   static @Nullable String targetDesc(String target) {
      int paren = target.indexOf('(');
      return paren >= 0 ? target.substring(paren) : null;
   }

   static String targetName(String target) {
      String s = target;
      int paren = s.indexOf('(');
      if (paren >= 0) {
         s = s.substring(0, paren);
      }
      int semi = s.lastIndexOf(';');
      if (semi >= 0) {
         s = s.substring(semi + 1);
      }
      return s.isEmpty() || s.contains("*") ? "*" : s;
   }

   /** StateKey.EX_* bits whose fields this frame's submit doesn't read (0 = full key). */
   int exclusions(LivingEntityRenderState state) {
      return switch (this.kind) {
         case PLAIN -> StateKey.EX_AGE | StateKey.EX_WALK;
         // every stand part (stand model and the armor model on it) is its pose, never the age or walk (headAndRootIgnoreAgeAndWalk);
         // the submit reads no walk field (submitReadSetsArePinned). Hand items follow those posed arms, so held items are fine too.
         case ARMOR_STAND -> StateKey.EX_AGE | StateKey.EX_WALK | StateKey.EX_WIGGLE;
         case HUMANOID -> state instanceof HumanoidRenderState h ? humanoid(h) : 0;
         default -> state instanceof AvatarRenderState a
            && a.arrowCount == 0
            && a.stingerCount == 0
            && a.parrotOnLeftShoulder == null
            && a.parrotOnRightShoulder == null ? humanoid(a) : 0;
      };
   }

   // hands empty: no layer reads the (age-bobbed) arms. Head and root don't depend on age, nor on walk unless swimming.
   private static int humanoid(HumanoidRenderState h) {
      if (!h.rightHandItemState.isEmpty() || !h.leftHandItemState.isEmpty()) {
         return 0;
      }
      return StateKey.EX_AGE | (h.swimAmount == 0.0F ? StateKey.EX_WALK : 0);
   }

   // What setupRotations reads of ageInTicks: floor(age) while shaking, age while spin attacking
   static long shakeTerm(LivingEntityRenderer<?, ?, ?> renderer, LivingEntityRenderState state) {
      return ((LivingEntityRendererAccess)renderer).aeterna$isShaking(state) ? 1L << 32 | Mth.floor(state.ageInTicks) & 0xFFFFFFFFL : 0L;
   }

   static long spinTerm(LivingEntityRenderState state) {
      return state.isAutoSpinAttack ? 1L << 32 | Float.floatToRawIntBits(state.ageInTicks) & 0xFFFFFFFFL : 0L;
   }

   // ArmorStandRenderer.setupRotations reads wiggle only while < 5
   static long wiggleTerm(LivingEntityRenderState state) {
      return state instanceof ArmorStandRenderState a && a.wiggle < 5.0F ? Float.floatToRawIntBits(a.wiggle) : NO_WIGGLE;
   }
}
