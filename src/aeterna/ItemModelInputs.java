package io.github.aeterna;

import io.github.aeterna.mixin.ConditionalItemModelAccessor;
import io.github.aeterna.mixin.ItemStackRenderStateAccessor;
import io.github.aeterna.mixin.RangeSelectItemModelAccessor;
import io.github.aeterna.mixin.SelectItemModelAccessor;
import it.unimi.dsi.fastutil.objects.Object2ByteOpenHashMap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.RangeSelectItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.client.renderer.item.properties.conditional.ComponentMatches;
import net.minecraft.client.renderer.item.properties.conditional.HasComponent;
import net.minecraft.client.renderer.item.properties.select.ComponentContents;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.predicates.DataComponentPredicate;
import net.minecraft.core.component.predicates.DataComponentPredicates;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Item model inputs, classified per resource reload (ModelManager.apply) with ItemModelMemo / ItemAppearanceCache rules.
// STACK_ONLY: output = f(item, visual components). PATH: select/condition/range nodes over stack-only leaves; each lookup
// walks the decisions once (vanilla order, so stateful properties like compass wobble advance as in vanilla) and the chosen
// node chain is part of the key. UNCACHEABLE: anything else, vanilla every frame.
public final class ItemModelInputs {
   public static final byte STACK_ONLY = 0;
   public static final byte PATH = 1;
   public static final byte UNCACHEABLE = 2;
   public static final String[] CLASS_NAMES = {"stackOnly", "path", "uncacheable"};
   public static final int MAX_DEPTH = ItemModelMemo.MAX_DEPTH;

   private static final Object2ByteOpenHashMap<Identifier> CLASSES = new Object2ByteOpenHashMap<>();
   // root model identity -> class, for model ids not in the reload map (missing model and later lookups)
   private static final IdentityHashMap<ItemModel, Byte> BY_ROOT = new IdentityHashMap<>();
   private static final long[] CLASS_COUNTS = new long[3];
   private static final TreeMap<String, long[]> UNCACHEABLE_REASONS = new TreeMap<>();
   private static final TreeMap<String, long[]> DECISION_PROPERTIES = new TreeMap<>();
   public static int generation;
   public static long precomputeNs;
   public static int models;
   public static int unenumerableSelects;
   // a decision may read a component the visual key ignores (or could not be enumerated): HUD fingerprint keeps every component
   public static volatile boolean decisionsReadNonVisual;

   static {
      CLASSES.defaultReturnValue((byte)-1);
   }

   private ItemModelInputs() {
   }

   // ModelManager.apply TAIL (render thread): the new baked item models are live
   public static void precompute(Map<Identifier, ItemModel> baked, java.util.function.Predicate<DataComponentType<?>> nonVisual) {
      long t0 = System.nanoTime();
      CLASSES.clear();
      BY_ROOT.clear();
      java.util.Arrays.fill(CLASS_COUNTS, 0L);
      UNCACHEABLE_REASONS.clear();
      DECISION_PROPERTIES.clear();
      unenumerableSelects = 0;
      boolean readsNonVisual = false;
      IdentityHashMap<Object, Boolean> scanned = new IdentityHashMap<>();
      for (Map.Entry<Identifier, ItemModel> e : baked.entrySet()) {
         ItemModel root = e.getValue();
         byte c = classifyRoot(root, true);
         CLASSES.put(e.getKey(), c);
         CLASS_COUNTS[c]++;
         if (c == PATH) {
            readsNonVisual |= scanDecisions(root, 0, nonVisual, scanned);
         }
      }
      decisionsReadNonVisual = readsNonVisual || unenumerableSelects > 0;
      models = baked.size();
      generation++;
      precomputeNs = System.nanoTime() - t0;
      Aeterna.LOG.info(
         "[GUI][ITEM_MODEL_INPUTS] gen={} models={} stackOnly={} path={} uncacheable={} reasons={} decisions={} unenumerableSelects={} readsNonVisual={} ms={}",
         generation, models, CLASS_COUNTS[STACK_ONLY], CLASS_COUNTS[PATH], CLASS_COUNTS[UNCACHEABLE], countsText(UNCACHEABLE_REASONS),
         countsText(DECISION_PROPERTIES), unenumerableSelects, decisionsReadNonVisual, String.format(Locale.ROOT, "%.2f", precomputeNs / 1e6)
      );
   }

   public static void clear() {
      CLASSES.clear();
      BY_ROOT.clear();
   }

   /** Class of the stack's model; {@code root} = ModelManager.getItemModel(modelId). */
   public static byte classOf(Identifier modelId, ItemModel root) {
      byte c = CLASSES.getByte(modelId);
      if (c >= 0) {
         return c;
      }
      Byte b = BY_ROOT.get(root);
      if (b == null) {
         b = classifyRoot(root, false);
         BY_ROOT.put(root, b);
      }
      return b;
   }

   static byte classifyRoot(ItemModel root, boolean count) {
      if (ItemAppearanceCache.classify(root, 0)) {
         return STACK_ONLY;
      }
      int v = ItemModelMemo.classifyTree(root, 0, false);
      if (v == -1) {
         return PATH;
      }
      if (v == ItemModelMemo.V_STACK_ONLY) {
         return STACK_ONLY;
      }
      if (count) {
         String reason = ItemModelMemo.VANILLA_NAMES[v] + ":" + root.getClass().getSimpleName();
         UNCACHEABLE_REASONS.computeIfAbsent(reason, k -> new long[1])[0]++;
      }
      return UNCACHEABLE;
   }

   /** The chosen leaf of a PATH walk must itself be stack-only (select children are only classified when reached). */
   public static boolean stackOnlyLeaf(ItemModel leaf) {
      return ItemAppearanceCache.classify(leaf, 0);
   }

   /**
    * Vanilla's decision walk (SelectItemModel / ConditionalItemModel / RangeSelectItemModel.update): each property evaluated once,
    * same arguments and owner mapping. Fills path[0..depth-1] (last = leaf). Returns depth, or -1 for a runaway chain.
    */
   public static int walk(ItemModel root, ItemStack item, @Nullable ClientLevel level, @Nullable LivingEntity owner, int seed, Object[] path) {
      ItemModel node = root;
      int depth = 0;
      ItemDisplayContext context = ItemDisplayContext.GUI;
      while (true) {
         if (depth == MAX_DEPTH) {
            return -1;
         }
         path[depth++] = node;
         Class<?> c = node.getClass();
         if (c == SelectItemModel.class) {
            SelectItemModelAccessor a = (SelectItemModelAccessor)node;
            Object value = a.aeterna$property().get(item, level, owner, seed, context);
            node = a.aeterna$models().get(value, level);
         } else if (c == ConditionalItemModel.class) {
            ConditionalItemModelAccessor a = (ConditionalItemModelAccessor)node;
            node = a.aeterna$property().get(item, level, owner, seed, context) ? a.aeterna$onTrue() : a.aeterna$onFalse();
         } else if (c == RangeSelectItemModel.class) {
            RangeSelectItemModelAccessor a = (RangeSelectItemModelAccessor)node;
            float value = a.aeterna$property().get(item, level, owner, seed) * a.aeterna$scale();
            node = ItemModelMemo.rangeChild(a.aeterna$thresholds(), a.aeterna$models(), a.aeterna$fallback(), value);
         } else {
            return depth;
         }
      }
   }

   /** = ItemModelResolver.updateForTopItem(out, item, GUI, level, owner, seed) for a walked chain, without re-evaluating it. */
   public static void resolveFromWalk(
      ItemModelResolver resolver, boolean oversizedInGui, ItemStackRenderState out, ItemStack item, @Nullable ClientLevel level,
      @Nullable LivingEntity owner, int seed, Object[] path, int depth
   ) {
      out.clear();
      ((ItemStackRenderStateAccessor)out).aeterna$setDisplayContext(ItemDisplayContext.GUI);
      out.setOversizedInGui(oversizedInGui);
      for (int i = 0; i < depth - 1; i++) {
         out.appendModelIdentityElement(path[i]);
      }
      ((ItemModel)path[depth - 1]).update(out, item, resolver, ItemDisplayContext.GUI, level, owner, seed);
   }

   public static int pathHash(Object[] path, int depth) {
      int h = depth;
      for (int i = 0; i < depth; i++) {
         h = h * 31 + System.identityHashCode(path[i]);
      }
      return h;
   }

   public static boolean samePath(Object @Nullable [] a, int depthA, Object[] b, int depthB) {
      if (depthA != depthB || a == null) {
         return false;
      }
      for (int i = 0; i < depthA; i++) {
         if (a[i] != b[i]) {
            return false;
         }
      }
      return true;
   }

   // ---- reload-time decision scan (HUD fingerprint: which components can a decision read) ----

   private static boolean scanDecisions(ItemModel model, int depth, java.util.function.Predicate<DataComponentType<?>> nonVisual, IdentityHashMap<Object, Boolean> seen) {
      if (depth > MAX_DEPTH || seen.put(model, Boolean.TRUE) != null) {
         return false;
      }
      Class<?> c = model.getClass();
      boolean reads = false;
      if (c == SelectItemModel.class) {
         SelectItemModelAccessor a = (SelectItemModelAccessor)model;
         reads = propertyReadsNonVisual(a.aeterna$property(), nonVisual);
         Collection<ItemModel> children = selectChildren(a.aeterna$models());
         if (children == null) {
            unenumerableSelects++;
         } else {
            for (ItemModel child : children) {
               reads |= scanDecisions(child, depth + 1, nonVisual, seen);
            }
         }
      } else if (c == ConditionalItemModel.class) {
         ConditionalItemModelAccessor a = (ConditionalItemModelAccessor)model;
         reads = propertyReadsNonVisual(a.aeterna$property(), nonVisual);
         reads |= scanDecisions(a.aeterna$onTrue(), depth + 1, nonVisual, seen);
         reads |= scanDecisions(a.aeterna$onFalse(), depth + 1, nonVisual, seen);
      } else if (c == RangeSelectItemModel.class) {
         RangeSelectItemModelAccessor a = (RangeSelectItemModelAccessor)model;
         reads = propertyReadsNonVisual(a.aeterna$property(), nonVisual);
         reads |= scanDecisions(a.aeterna$fallback(), depth + 1, nonVisual, seen);
         for (ItemModel m : a.aeterna$models()) {
            reads |= scanDecisions(m, depth + 1, nonVisual, seen);
         }
      }
      return reads;
   }

   static boolean propertyReadsNonVisual(Object baked, java.util.function.Predicate<DataComponentType<?>> nonVisual) {
      Object property = unwrapProperty(baked);
      if (property == null) {
         DECISION_PROPERTIES.computeIfAbsent("opaque:" + baked.getClass().getSimpleName(), k -> new long[1])[0]++;
         return true;
      }
      DECISION_PROPERTIES.computeIfAbsent(property.getClass().getSimpleName(), k -> new long[1])[0]++;
      if (property instanceof HasComponent h) {
         return nonVisual.test(h.componentType());
      }
      if (property instanceof ComponentContents<?> cc) {
         return nonVisual.test(cc.componentType());
      }
      if (property instanceof ComponentMatches m) {
         DataComponentPredicate.Type<?> t = m.predicate().type();
         // predicate types over visual components; anything else (custom_data, attribute modifiers, jukebox, modded) = non-visual
         return !(t == DataComponentPredicates.DAMAGE || t == DataComponentPredicates.ENCHANTMENTS || t == DataComponentPredicates.STORED_ENCHANTMENTS
            || t == DataComponentPredicates.POTIONS || t == DataComponentPredicates.CONTAINER || t == DataComponentPredicates.BUNDLE_CONTENTS
            || t == DataComponentPredicates.FIREWORK_EXPLOSION || t == DataComponentPredicates.FIREWORKS || t == DataComponentPredicates.WRITABLE_BOOK
            || t == DataComponentPredicates.WRITTEN_BOOK || t == DataComponentPredicates.ARMOR_TRIM || t == DataComponentPredicates.VILLAGER_VARIANT);
      }
      // other vanilla properties read the owner/level/time or visual components; unknown (modded) ones are assumed to read anything
      return !property.getClass().getName().startsWith("net.minecraft.");
   }

   // ConditionalItemModel bakes its property into a context-swapping lambda when a RegistryContextSwapper exists: the original
   // property is one of its captured fields. null = cannot see through it (treated as reading anything).
   static @Nullable Object unwrapProperty(Object baked) {
      if (baked instanceof net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty
         || baked instanceof net.minecraft.client.renderer.item.properties.select.SelectItemModelProperty<?>
         || baked instanceof net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty) {
         return baked;
      }
      try {
         for (Field f : baked.getClass().getDeclaredFields()) {
            if (net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty.class.isAssignableFrom(f.getType())) {
               f.setAccessible(true);
               Object v = f.get(baked);
               if (v != null) {
                  return v;
               }
            }
         }
      } catch (ReflectiveOperationException | RuntimeException ignored) {
         // opaque
      }
      return null;
   }

   // SelectItemModel's children live in the ModelSelector lambda's captured Object2ObjectMap (values + default = fallback)
   static @Nullable Collection<ItemModel> selectChildren(Object selector) {
      try {
         for (Field f : selector.getClass().getDeclaredFields()) {
            if (Map.class.isAssignableFrom(f.getType())) {
               f.setAccessible(true);
               Object v = f.get(selector);
               if (v instanceof it.unimi.dsi.fastutil.objects.Object2ObjectMap<?, ?> m) {
                  List<ItemModel> out = new ArrayList<>(m.size() + 1);
                  for (Object o : m.values()) {
                     if (o instanceof ItemModel im) {
                        out.add(im);
                     }
                  }
                  if (m.defaultReturnValue() instanceof ItemModel d) {
                     out.add(d);
                  }
                  return out;
               }
            }
         }
      } catch (ReflectiveOperationException | RuntimeException ignored) {
         // unenumerable: counted, the HUD fingerprint keeps every component
      }
      return null;
   }

   private static String countsText(Map<String, long[]> m) {
      StringBuilder sb = new StringBuilder("{");
      for (Map.Entry<String, long[]> e : m.entrySet()) {
         if (sb.length() > 1) {
            sb.append(", ");
         }
         sb.append(e.getKey()).append('=').append(e.getValue()[0]);
      }
      return sb.append('}').toString();
   }

   public static String describe() {
      return String.format(Locale.ROOT, "models gen %d: %d (stack %d path %d unc %d) nonvis %b %.1fms",
         generation, models, CLASS_COUNTS[STACK_ONLY], CLASS_COUNTS[PATH], CLASS_COUNTS[UNCACHEABLE], decisionsReadNonVisual, precomputeNs / 1e6);
   }

   public static String describeJson() {
      StringBuilder sb = new StringBuilder(256);
      sb.append(String.format(Locale.ROOT,
         "{\"generation\": %d, \"models\": %d, \"stackOnly\": %d, \"path\": %d, \"uncacheable\": %d, \"unenumerableSelects\": %d, \"decisionsReadNonVisual\": %b, \"precomputeMs\": %.3f, \"uncacheableReasons\": {",
         generation, models, CLASS_COUNTS[STACK_ONLY], CLASS_COUNTS[PATH], CLASS_COUNTS[UNCACHEABLE], unenumerableSelects, decisionsReadNonVisual, precomputeNs / 1e6));
      appendCounts(sb, UNCACHEABLE_REASONS);
      sb.append("}, \"decisionProperties\": {");
      appendCounts(sb, DECISION_PROPERTIES);
      return sb.append("}}").toString();
   }

   private static void appendCounts(StringBuilder sb, Map<String, long[]> m) {
      boolean first = true;
      for (Map.Entry<String, long[]> e : m.entrySet()) {
         if (!first) {
            sb.append(", ");
         }
         first = false;
         sb.append('"').append(e.getKey().replace("\"", "'")).append("\": ").append(e.getValue()[0]);
      }
   }
}
