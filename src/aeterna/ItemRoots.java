package io.github.aeterna;

import java.util.WeakHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * The root item model ItemModelResolver draws a stack with, taken from vanilla's own appendItemLayers (ItemRootCaptureMixin at
 * the root's update), so every hook on the model id, the stack or the lookup applies (built-in Pack Disabler / Custom Textures,
 * the standalone packdisabler mod, anything else). The single source of the root for every Aeterna item cache.
 *
 * <p>Captured once per stack instance and display context (probe: updateForTopItem runs up to the root's update, which is
 * skipped, so no property is evaluated) and reused while the stack's item, component map, component version and count are
 * unchanged (an untracked component map: while the stack equals a copy). Resolutions from a cached decision walk also run inside vanilla's updateForTopItem: only the root's update is
 * replaced by the walked chain, and only if the root vanilla reaches is still the walked one (else vanilla resolves and the
 * stack's roots are dropped).
 */
public final class ItemRoots {
   private static final int IDLE = 0;
   private static final int PROBE = 1;
   private static final int SUBSTITUTE = 2;
   private static final int CONTEXTS = ItemDisplayContext.values().length;
   private static final WeakHashMap<ItemStack, Root[]> ROOTS = new WeakHashMap<>(256);

   private static int mode;
   // the thread a probe / substitution runs on: a resolution on any other thread is vanilla
   private static @Nullable Thread modeThread;
   private static @Nullable ItemModel probedModel;
   private static @Nullable Identifier probedId;
   private static @Nullable ItemStack probedStack;
   private static @Nullable ItemModel expectedRoot;
   private static Object @Nullable [] chain;
   private static int chainDepth;
   private static boolean substituted;
   private static @Nullable ItemStackRenderState scratch;

   public static long hits;
   // Bumped by clear(): every root resolved before it is void (a pack / Pack Disabler / Custom Textures change, reload, unload).
   // A cache that reuses a resolution without re-reading its root (ItemAppearanceCache) records this and compares it.
   public static int generation;
   public static long probes;
   public static long substitutions;
   // the root vanilla reached differed from the walked one (a hook changed its answer for an unchanged stack, or a reload)
   public static long rootMoved;

   private ItemRoots() {
   }

   public static final class Root {
      // null = vanilla draws nothing (no item_model after every hook)
      public final @Nullable ItemModel model;
      public final @Nullable Identifier id;
      // the stack the root's update received when a hook replaced it; never the stack itself (it is the weak key)
      final @Nullable ItemStack replaced;
      final Item item;
      final DataComponentMap components;
      final int version;
      final int count;
      // untracked component map (no version): equality with this copy decides instead
      final @Nullable ItemStack snapshot;

      Root(@Nullable ItemModel model, @Nullable Identifier id, @Nullable ItemStack replaced, ItemStack stack, int version) {
         this.model = model;
         this.id = id;
         this.replaced = replaced;
         this.item = stack.getItem();
         this.components = stack.getComponents();
         this.version = version;
         this.count = stack.getCount();
         this.snapshot = version < 0 ? stack.copy() : null;
      }

      /** The stack the root's tree reads (decision walks evaluate their properties on it). */
      public ItemStack drawn(ItemStack stack) {
         return this.replaced != null ? this.replaced : stack;
      }

      boolean validFor(ItemStack stack, int version) {
         if (version < 0) {
            return this.snapshot != null && ItemStack.matches(this.snapshot, stack);
         }
         return this.version == version && this.components == stack.getComponents() && this.item == stack.getItem() && this.count == stack.getCount();
      }
   }

   public static void clear() {
      ROOTS.clear();
      generation++;
   }

   public static void invalidate(ItemStack stack) {
      ROOTS.remove(stack);
   }

   /** The stack's component-map version (bumped by every mutator), -1 when the map isn't tracked. */
   public static int componentVersion(ItemStack stack) {
      return stack.getComponents() instanceof ComponentVersionHolder h ? h.aeterna$componentVersion() : -1;
   }

   /** Root of a non-empty stack as {@code resolver.updateForTopItem(.., stack, context, level, owner, seed)} would draw it. */
   public static Root of(ItemModelResolver resolver, ItemStack stack, ItemDisplayContext context, @Nullable Level level, @Nullable ItemOwner owner, int seed) {
      int version = componentVersion(stack);
      Root[] roots = ROOTS.get(stack);
      if (roots != null) {
         Root r = roots[context.ordinal()];
         if (r != null && r.validFor(stack, version)) {
            hits++;
            return r;
         }
      }
      Root r = probe(resolver, stack, context, level, owner, seed, version);
      if (roots == null) {
         roots = new Root[CONTEXTS];
         ROOTS.put(stack, roots);
      }
      roots[context.ordinal()] = r;
      return r;
   }

   private static Root probe(ItemModelResolver resolver, ItemStack stack, ItemDisplayContext context, @Nullable Level level, @Nullable ItemOwner owner, int seed, int version) {
      ItemStackRenderState s = scratch;
      if (s == null) {
         s = new ItemStackRenderState();
         scratch = s;
      }
      probes++;
      modeThread = Thread.currentThread();
      mode = PROBE;
      try {
         resolver.updateForTopItem(s, stack, context, level, owner, seed);
         ItemStack received = probedStack;
         return new Root(probedModel, probedId, received == stack ? null : received, stack, version);
      } finally {
         mode = IDLE;
         probedModel = null;
         probedId = null;
         probedStack = null;
         s.clear();
      }
   }

   /**
    * {@code resolver.updateForTopItem(out, stack, context, level, owner, seed)} with the root's update replaced by the walked chain
    * {@code path[0..depth-1]} (path[0] = root.model, last = leaf; depth 0 = the root itself, no walk): identity elements of the
    * decision nodes, then the leaf's update, no property evaluated again. false = the root vanilla reached was not root.model:
    * vanilla resolved {@code out} itself (correct, but nothing may be cached from it) and the stack's roots were dropped.
    */
   public static boolean resolve(
      ItemModelResolver resolver, ItemStackRenderState out, ItemStack stack, ItemDisplayContext context, @Nullable Level level,
      @Nullable ItemOwner owner, int seed, Root root, Object @Nullable [] path, int depth
   ) {
      modeThread = Thread.currentThread();
      mode = SUBSTITUTE;
      expectedRoot = root.model;
      chain = path;
      chainDepth = depth;
      substituted = false;
      try {
         resolver.updateForTopItem(out, stack, context, level, owner, seed);
      } finally {
         mode = IDLE;
         expectedRoot = null;
         chain = null;
      }
      if (substituted) {
         substitutions++;
         return true;
      }
      rootMoved++;
      invalidate(stack);
      return false;
   }

   /**
    * ItemRootCaptureMixin, at the root's update in appendItemLayers (after every hook): true = handled here, vanilla's update is
    * skipped. Only the first root reached during a probe / substitution is taken; nested resolutions (bundle contents) are vanilla.
    */
   public static boolean intercept(
      ItemModel model, ItemStackRenderState out, ItemStack stack, ItemModelResolver resolver, ItemDisplayContext context,
      @Nullable ClientLevel level, @Nullable ItemOwner owner, int seed, @Nullable Identifier id
   ) {
      int m = mode;
      if (m == IDLE || modeThread != Thread.currentThread()) {
         return false;
      }
      mode = IDLE;
      if (m == PROBE) {
         probedModel = model;
         probedId = id;
         probedStack = stack;
         return true;
      }
      Object[] path = chain;
      int depth = chainDepth;
      if (model != expectedRoot) {
         return false;
      }
      substituted = true;
      if (depth == 0 || path == null) {
         model.update(out, stack, resolver, context, level, owner, seed);
         return true;
      }
      for (int i = 0; i < depth - 1; i++) {
         out.appendModelIdentityElement(path[i]);
      }
      ((ItemModel)path[depth - 1]).update(out, stack, resolver, context, level, owner, seed);
      return true;
   }

   public static String summary() {
      return String.format(java.util.Locale.ROOT, "roots hit %d probe %d substituted %d moved %d", hits, probes, substitutions, rootMoved);
   }
}
