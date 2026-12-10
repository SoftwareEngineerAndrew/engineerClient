package io.github.aeterna;

import io.github.aeterna.mixin.ConditionalItemModelAccessor;
import io.github.aeterna.mixin.ItemStackRenderStateAccessor;
import io.github.aeterna.mixin.ItemLayerRenderStateAccessor;
import io.github.aeterna.mixin.RangeSelectItemModelAccessor;
import io.github.aeterna.mixin.SelectItemModelAccessor;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.RangeSelectItemModel;
import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Decision-path memo for held / worn item models whose tree reads the owner, level or time (select / condition / range_dispatch:
 * bow pull, crossbow charge, compass, clock, using_item, ...), which ItemAppearanceCache resolves every frame.
 *
 * <p>Every frame the walk evaluates ONLY the property at each select / condition / range node, exactly once and in vanilla's
 * order (so stateful properties like the compass / clock wobble advance exactly as in vanilla), and records the chain of chosen
 * nodes. The leaf it lands on must be stack-only (ItemAppearanceCache.classify): then the leaf's output is a function of (stack,
 * display context) alone, so when the chain, the stack and the context match the last resolution of this render state the state
 * already holds what vanilla would produce and nothing else runs. Otherwise vanilla's updateForTopItem resolves it with the root's
 * update replaced by the walked chain (ItemRoots.resolve), so the properties are never evaluated twice. The root is the one
 * vanilla's appendItemLayers reaches after every mod hook (ItemRoots).
 *
 * <p>Trees containing anything else (composite above a dynamic node, bundle, modded node, a leaf with an owner-dependent tint)
 * stay on vanilla, counted per reason, logged once per model id.
 */
public final class ItemModelMemo {
   // A/B: Item & Name Tag Engine > Item Model Memo (off = vanilla resolution for every dynamic tree, as before).
   public static volatile boolean enabled = true;
   // Shadow: on every memo hit also resolve the vanilla way into a scratch state and compare layer by layer. Evaluates the
   // properties a second time (a compass / clock needle advances its wobble twice per frame while this is on).
   public static volatile boolean shadowVerify = false;

   public static final int MAX_DEPTH = 16;

   public static final int V_NOT_TREE = 0;
   public static final int V_COMPOSITE_OR_OTHER = 1;
   public static final int V_DYNAMIC_LEAF = 2;
   public static final int V_TOO_DEEP = 3;
   public static final int V_STACK_ONLY = 4;
   public static final int VANILLA_COUNT = 5;
   public static final String[] VANILLA_NAMES = {"noModel", "otherNode", "dynamicLeaf", "tooDeep", "stackOnly"};
   public static final long[] VANILLA = new long[VANILLA_COUNT];

   public static long hits;
   public static long misses;
   public static long pathChanges;
   public static long stackChanges;
   // same stack object + count, but its components were edited in place (version moved): the identity fast path refused it and
   // the full ItemStack.matches comparison decided (inPlaceEditHits = content still equal, inPlaceEditMisses = re-resolved)
   public static long inPlaceEditHits;
   public static long inPlaceEditMisses;
   public static long contextChanges;
   public static long shadowChecks;
   public static long shadowMismatches;
   public static long walkNs;
   public static long resolveNs;

   // structural verdict per root model: V_* (or -1 = memoable). Bounded by the loaded item models; cleared with the caches.
   static final IdentityHashMap<ItemModel, Integer> VERDICT = new IdentityHashMap<>();
   private static final Object[] PATH = new Object[MAX_DEPTH];
   // property kind -> path changes (logged / prof): which properties actually move
   public static final Map<String, long[]> CHANGES_BY_PROPERTY = new HashMap<>();
   private static final java.util.Set<Identifier> LOGGED_VANILLA = new java.util.HashSet<>();
   private static int missLogs;

   private ItemModelMemo() {
   }

   public static void clear() {
      VERDICT.clear();
      LOGGED_VANILLA.clear();
   }

   static final class Record {
      final Object[] path = new Object[MAX_DEPTH];
      int depth;
      @Nullable ItemStack from;
      @Nullable ItemStack source;
      // source's component version when it was last proven equal to `from` (-1 = unknown: identity fast path never taken)
      int sourceVersion = -1;
      @Nullable ItemDisplayContext context;

      // the render state no longer holds what this record describes (vanilla or another path resolved into it)
      void forget() {
         this.depth = 0;
         this.from = null;
         this.source = null;
         this.sourceVersion = -1;
      }
   }

   /** Every path that leaves {@code out} resolved by something other than the memo must forget its record. */
   public static void forget(ItemStackRenderState out) {
      if (((ItemAppearanceCache.Holder)out).aeterna$memo() instanceof Record r) {
         r.forget();
      }
   }

   /** Caching off (Aeterna / appearance cache off): vanilla resolves, nothing is recorded or reused. */
   public static void bypass(ItemStackRenderState out) {
      ItemAppearanceCache.Holder h = (ItemAppearanceCache.Holder)out;
      if (h.aeterna$resolvedFrom() != null) {
         h.aeterna$setResolvedFrom(null, null);
      }
      if (h.aeterna$memo() instanceof Record r) {
         r.forget();
      }
   }

   /** The recorded resolution is the one for this walk: same chain, context and stack (out last resolved by the memo). */
   static boolean matches(@Nullable Record rec, Object[] path, int depth, ItemDisplayContext context, @Nullable ItemDisplayContext outContext, ItemStack item, int itemVersion) {
      return samePath(rec, path, depth) && sameContext(rec, context, outContext) && sameStack(rec, item, itemVersion);
   }

   static boolean samePath(@Nullable Record rec, Object[] path, int depth) {
      if (rec == null || rec.depth != depth) {
         return false;
      }
      for (int i = 0; i < depth; i++) {
         if (rec.path[i] != path[i]) {
            return false;
         }
      }
      return true;
   }

   static boolean sameContext(@Nullable Record rec, ItemDisplayContext context, @Nullable ItemDisplayContext outContext) {
      return rec != null && rec.context == context && outContext == context;
   }

   static boolean sameStack(@Nullable Record rec, ItemStack item, int itemVersion) {
      if (rec == null || rec.from == null) {
         return false;
      }
      if (identityHit(item == rec.source, item.getCount(), rec.from.getCount(), itemVersion, rec.sourceVersion)) {
         return true;
      }
      boolean same = ItemStack.matches(rec.from, item);
      if (item == rec.source && item.getCount() == rec.from.getCount()) {
         if (same) inPlaceEditHits++; else inPlaceEditMisses++;
      }
      return same;
   }

   static void remember(Record rec, Object[] path, int depth, ItemStack item, boolean sameStack, int itemVersion, ItemDisplayContext context) {
      System.arraycopy(path, 0, rec.path, 0, depth);
      Arrays.fill(rec.path, depth, MAX_DEPTH, null);
      rec.depth = depth;
      if (!sameStack || rec.from == null) {
         rec.from = item.copy();
      }
      rec.source = item;
      rec.sourceVersion = itemVersion;
      rec.context = context;
   }

   static int componentVersion(ItemStack stack) {
      return stack.getComponents() instanceof ComponentVersionHolder h ? h.aeterna$componentVersion() : -1;
   }

   /**
    * Identity fast path: the very stack object resolved last time, same count, and its components were not mutated since
    * (PatchedDataComponentMap version, bumped by every mutator). A stack edited in place (same object) must fall through to the
    * full ItemStack.matches comparison, else the memo keeps a stale leaf.
    */
   static boolean identityHit(boolean sameObject, int count, int recordedCount, int version, int recordedVersion) {
      return sameObject && count == recordedCount && version != -1 && version == recordedVersion;
   }

   /** Pure: is this root a memo tree? -1 = yes, else the V_* reason. */
   static int verdict(ItemModel model) {
      Integer v = VERDICT.get(model);
      if (v == null) {
         v = classifyTree(model, 0, false);
         VERDICT.put(model, v);
      }
      return v;
   }

   // dynamicSeen: a select/condition/range node above this one
   static int classifyTree(ItemModel model, int depth, boolean dynamicSeen) {
      if (depth >= MAX_DEPTH) {
         return V_TOO_DEEP;
      }
      Class<?> c = model.getClass();
      if (c == SelectItemModel.class || c == ConditionalItemModel.class || c == RangeSelectItemModel.class) {
         // every reachable child must be memoable; select children are not enumerable (the selector may remap per level), so a
         // select node is accepted and its chosen child is classified when the walk reaches it (see walk()).
         if (c == ConditionalItemModel.class) {
            ConditionalItemModelAccessor a = (ConditionalItemModelAccessor)model;
            int t = classifyTree(a.aeterna$onTrue(), depth + 1, true);
            return t != -1 ? t : classifyTree(a.aeterna$onFalse(), depth + 1, true);
         }
         if (c == RangeSelectItemModel.class) {
            RangeSelectItemModelAccessor a = (RangeSelectItemModelAccessor)model;
            int r = classifyTree(a.aeterna$fallback(), depth + 1, true);
            for (ItemModel m : a.aeterna$models()) {
               if (r != -1) {
                  return r;
               }
               r = classifyTree(m, depth + 1, true);
            }
            return r;
         }
         return -1;
      }
      if (ItemAppearanceCache.classify(model, 0)) {
         return dynamicSeen ? -1 : V_STACK_ONLY;
      }
      return c == net.minecraft.client.renderer.item.CompositeModel.class || c.getName().startsWith("net.minecraft.") ? (
         dynamicSeen ? V_DYNAMIC_LEAF : V_COMPOSITE_OR_OTHER
      ) : V_COMPOSITE_OR_OTHER;
   }

   /** Pure copy of RangeSelectItemModel.lastIndexLessOrEqual (private in vanilla); pinned equal by the tests. */
   public static int rangeIndex(float[] thresholds, float value) {
      if (thresholds.length < 16) {
         for (int i = 0; i < thresholds.length; i++) {
            if (thresholds[i] > value) {
               return i - 1;
            }
         }
         return thresholds.length - 1;
      }
      int index = Arrays.binarySearch(thresholds, value);
      return index < 0 ? ~index - 1 : index;
   }

   /** Range node choice = RangeSelectItemModel.update's. */
   public static ItemModel rangeChild(float[] thresholds, ItemModel[] models, ItemModel fallback, float value) {
      if (Float.isNaN(value)) {
         return fallback;
      }
      int index = rangeIndex(thresholds, value);
      return index == -1 ? fallback : models[index];
   }

   /**
    * Resolves {@code out} for (item, context, entity) like ItemModelResolver.updateForLiving, through the memo. false = not a memo
    * tree, nothing was evaluated, the caller runs vanilla.
    */
   public static boolean update(ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, LivingEntity entity) {
      ClientLevel level = entity.level() instanceof ClientLevel cl ? cl : null;
      return update(resolver, out, item, context, level, entity, entity.getId() + context.ordinal());
   }

   /** updateForLiving's arguments as updateForTopItem receives them. */
   static boolean update(
      ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, @Nullable ClientLevel level,
      @Nullable LivingEntity entity, int seed
   ) {
      if (resolve(resolver, out, item, context, level, entity, seed)) {
         return true;
      }
      forget(out);
      return false;
   }

   private static boolean resolve(
      ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, @Nullable ClientLevel level,
      @Nullable LivingEntity entity, int seed
   ) {
      if (!enabled || item.isEmpty()) {
         return false;
      }
      ItemRoots.Root rootInfo = ItemRoots.of(resolver, item, context, level, entity, seed);
      ItemModel root = rootInfo.model;
      if (root == null) {
         VANILLA[V_NOT_TREE]++;
         return false;
      }
      Identifier modelId = rootInfo.id;
      int verdict = verdict(root);
      if (verdict != -1) {
         VANILLA[verdict]++;
         if (verdict != V_STACK_ONLY && modelId != null && LOGGED_VANILLA.size() < 256 && LOGGED_VANILLA.add(modelId)) {
            Aeterna.LOG.info("[ItemMemo][Vanilla] model={} reason={} root={}", modelId, VANILLA_NAMES[verdict], root.getClass().getSimpleName());
         }
         return false;
      }
      long t0 = System.nanoTime();
      ItemStack drawn = rootInfo.drawn(item);
      ItemModel node = root;
      int depth = 0;
      Object changedProperty = null;
      ItemAppearanceCache.Holder holder = (ItemAppearanceCache.Holder)out;
      Record rec = holder.aeterna$memo() instanceof Record r ? r : null;
      // walk: one property evaluation per decision node, vanilla's argument order and owner mapping
      while (true) {
         if (depth == MAX_DEPTH) {
            // runaway chain: should be impossible after verdict(); resolve what was walked anyway (no second evaluation)
            break;
         }
         PATH[depth++] = node;
         Class<?> c = node.getClass();
         ItemModel next;
         Object property;
         if (c == SelectItemModel.class) {
            SelectItemModelAccessor a = (SelectItemModelAccessor)node;
            property = a.aeterna$property();
            Object value = a.aeterna$property().get(drawn, level, entity, seed, context);
            next = a.aeterna$models().get(value, level);
         } else if (c == ConditionalItemModel.class) {
            ConditionalItemModelAccessor a = (ConditionalItemModelAccessor)node;
            property = a.aeterna$property();
            next = a.aeterna$property().get(drawn, level, entity, seed, context) ? a.aeterna$onTrue() : a.aeterna$onFalse();
         } else if (c == RangeSelectItemModel.class) {
            RangeSelectItemModelAccessor a = (RangeSelectItemModelAccessor)node;
            property = a.aeterna$property();
            float value = a.aeterna$property().get(drawn, level, entity, seed) * a.aeterna$scale();
            next = rangeChild(a.aeterna$thresholds(), a.aeterna$models(), a.aeterna$fallback(), value);
         } else {
            break;
         }
         if (changedProperty == null && (rec == null || rec.depth <= depth || rec.path[depth] != next)) {
            changedProperty = property;
         }
         node = next;
      }
      ItemModel leaf = node;
      walkNs += System.nanoTime() - t0;

      boolean samePath = samePath(rec, PATH, depth);
      boolean sameContext = sameContext(rec, context, holder.aeterna$displayContext());
      int itemVersion = componentVersion(item);
      boolean sameStack = sameStack(rec, item, itemVersion);
      if (samePath && sameContext && sameStack && ItemAppearanceCache.classify(leaf, 0)) {
         rec.source = item;
         rec.sourceVersion = itemVersion;
         hits++;
         Arrays.fill(PATH, 0, depth, null);
         if (shadowVerify && entity != null) {
            shadow(resolver, out, item, context, entity, modelId);
         }
         return true;
      }

      // miss: vanilla updateForTopItem with the root's update replaced by this walk (no property evaluated again)
      long t1 = System.nanoTime();
      misses++;
      if (!samePath) {
         pathChanges++;
         if (changedProperty != null) {
            String kind = changedProperty.getClass().getSimpleName();
            CHANGES_BY_PROPERTY.computeIfAbsent(kind, k -> new long[1])[0]++;
            if (missLogs < 64) {
               missLogs++;
               Aeterna.LOG.info("[ItemMemo][PathChange] model={} property={} depth={} leaf={}", modelId, kind, depth, leaf.getClass().getSimpleName());
            }
         }
      } else if (!sameStack) {
         stackChanges++;
      } else {
         contextChanges++;
      }
      boolean walked = ItemRoots.resolve(resolver, out, item, context, level, entity, seed, rootInfo, PATH, depth);
      if (walked && ItemAppearanceCache.classify(leaf, 0)) {
         if (rec == null) {
            rec = new Record();
            holder.aeterna$setMemo(rec);
         }
         remember(rec, PATH, depth, item, sameStack, itemVersion, context);
      } else if (rec != null) {
         rec.forget();
      }
      Arrays.fill(PATH, 0, depth, null);
      resolveNs += System.nanoTime() - t1;
      return true;
   }

   private static @Nullable ItemStackRenderState scratch;
   private static int shadowLogs;

   private static void shadow(ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, LivingEntity entity, @Nullable Identifier modelId) {
      shadowChecks++;
      ItemStackRenderState s = scratch;
      if (s == null) {
         s = new ItemStackRenderState();
         scratch = s;
      }
      resolver.updateForLiving(s, item, context, entity);
      if (!sameResolution(out, s)) {
         shadowMismatches++;
         if (shadowLogs++ < 32) {
            Aeterna.LOG.warn("[ItemMemo][ShadowMismatch] model={} context={}", modelId, context);
         }
      }
      s.clear();
   }

   /** Layer-by-layer equality of two resolutions (what the submit reads). */
   public static boolean sameResolution(ItemStackRenderState a, ItemStackRenderState b) {
      ItemStackRenderStateAccessor ra = (ItemStackRenderStateAccessor)a;
      ItemStackRenderStateAccessor rb = (ItemStackRenderStateAccessor)b;
      int n = ra.aeterna$activeLayerCount();
      if (n != rb.aeterna$activeLayerCount()
         || a.isAnimated() != b.isAnimated()
         || ra.aeterna$oversizedInGui() != rb.aeterna$oversizedInGui()
         || ((ItemAppearanceCache.Holder)a).aeterna$displayContext() != ((ItemAppearanceCache.Holder)b).aeterna$displayContext()) {
         return false;
      }
      for (int i = 0; i < n; i++) {
         ItemLayerRenderStateAccessor la = (ItemLayerRenderStateAccessor)(Object)ra.aeterna$layers()[i];
         ItemLayerRenderStateAccessor lb = (ItemLayerRenderStateAccessor)(Object)rb.aeterna$layers()[i];
         if (la.aeterna$quads() != lb.aeterna$quads()
            || la.aeterna$usesBlockLight() != lb.aeterna$usesBlockLight()
            || la.aeterna$itemTransform() != lb.aeterna$itemTransform()
            || la.aeterna$foilType() != lb.aeterna$foilType()
            || !Objects.equals(la.aeterna$tintLayers(), lb.aeterna$tintLayers())
            || la.aeterna$specialRenderer() != lb.aeterna$specialRenderer()
            || !Objects.equals(la.aeterna$argumentForSpecialRendering(), lb.aeterna$argumentForSpecialRendering())) {
            return false;
         }
      }
      return true;
   }

   public static String summary() {
      return String.format(java.util.Locale.ROOT, "hit %d miss %d (path %d stack %d ctx %d) | inPlaceEdit %d/%d | vanilla %s | shadow %d/%d",
         hits, misses, pathChanges, stackChanges, contextChanges, inPlaceEditHits, inPlaceEditMisses, vanillaLine(), shadowMismatches, shadowChecks);
   }

   public static String vanillaLine() {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < VANILLA_COUNT; i++) {
         if (VANILLA[i] > 0) {
            sb.append(VANILLA_NAMES[i]).append('=').append(VANILLA[i]).append(' ');
         }
      }
      return sb.length() == 0 ? "-" : sb.toString().trim();
   }
}
