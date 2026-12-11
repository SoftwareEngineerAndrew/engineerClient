package io.github.aeterna;

import io.github.aeterna.mixin.CompositeModelAccessor;
import io.github.aeterna.mixin.SpecialModelWrapperAccessor;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import org.jspecify.annotations.Nullable;

/**
 * Head skins exactly as vanilla's head renderer draws them (PD5): the profile PlayerHeadSpecialRenderer.extractArgument hands the
 * skin cache, after every hook on its ItemStack.get (built-in Pack Disabler, the standalone packdisabler mod, anything else),
 * captured at that getOrDefault call (PlayerHeadProfileCaptureMixin) and checked BEFORE the cache answers. Completion is
 * monotonic, so "loaded" at that point means the drawn skin is the real one. An item cache keeps a resolution only when every
 * skin it drew had loaded: until then vanilla draws the default skin, which must never be kept. The single source of "is this
 * head's skin in" for every Aeterna item cache; none of them re-derives a profile from the stack.
 */
public final class HeadProfiles {
   private static final Object NO_HEAD = new Object();
   // root model -> the first head renderer in its composite / wrapper tree (ItemAppearanceCache.KIND_PROFILE shapes), or NO_HEAD
   private static final IdentityHashMap<ItemModel, Object> HEAD_OF = new IdentityHashMap<>();

   // the capture window: one resolution on one thread (render thread); a probe inside a window saves and restores it
   private static @Nullable Thread thread;
   private static int heads;
   private static @Nullable CompletableFuture<?> pending;

   // heads drawn inside a window / of them with the skin still loading / windows opened over an unclosed one (a resolution threw)
   public static long captures;
   public static long notLoaded;
   public static long reopened;
   // pre-resolution probes (hotbar keys) / probes that reached a head renderer but saw no skin cache read while the stack holds a
   // profile (a mod replaced the call: not provably loaded, so not stack-only)
   public static long probes;
   public static long uncaptured;

   private HeadProfiles() {
   }

   public static void clear() {
      HEAD_OF.clear();
   }

   /** Opens the window around one resolution a cache may keep. */
   public static void begin() {
      if (thread == Thread.currentThread()) {
         reopened++;
      }
      thread = Thread.currentThread();
      heads = 0;
      pending = null;
   }

   /** Closes the window: the first skin lookup that hadn't finished when its head was drawn, or null when every drawn skin had. */
   public static @Nullable CompletableFuture<?> end() {
      CompletableFuture<?> p = thread == Thread.currentThread() ? pending : null;
      thread = null;
      heads = 0;
      pending = null;
      return p;
   }

   /** PlayerHeadProfileCaptureMixin, at extractArgument's getOrDefault (after every hook on the profile), before the cache answers. */
   public static void onExtract(PlayerSkinRenderCache cache, ResolvableProfile profile) {
      if (thread != Thread.currentThread()) {
         return;
      }
      heads++;
      captures++;
      // a memoized resolved skin is loaded by definition: no second Guava lookup (P05; was one per head inside a window)
      if (pending == null && !SkinInfoMemo.resolved(profile)) {
         note(cache.lookup(profile));
      }
   }

   static void note(CompletableFuture<?> lookup) {
      if (thread != Thread.currentThread()) {
         return;
      }
      if (pending == null && !lookup.isDone()) {
         pending = lookup;
         notLoaded++;
      }
   }

   static int heads() {
      return heads;
   }

   /**
    * Before any resolution (hotbar keys): has the skin vanilla would draw for {@code root} and {@code stack} loaded. Asks the root
    * tree's own head renderer (extractArgument, so every hook applies); a root with no head renderer is trivially loaded.
    */
   public static boolean loaded(ItemRoots.Root root, ItemStack stack) {
      ItemModel model = root.model;
      if (model == null) {
         return true;
      }
      Object head = HEAD_OF.get(model);
      if (head == null) {
         head = findHead(model, 0);
         HEAD_OF.put(model, head == null ? NO_HEAD : head);
      }
      if (head == NO_HEAD || head == null) {
         return true;
      }
      probes++;
      ItemStack drawn = root.drawn(stack);
      Thread t = thread;
      int h = heads;
      CompletableFuture<?> p = pending;
      thread = Thread.currentThread();
      heads = 0;
      pending = null;
      int seen;
      CompletableFuture<?> result;
      try {
         ((PlayerHeadSpecialRenderer)head).extractArgument(drawn);
      } finally {
         seen = heads;
         result = pending;
         thread = t;
         heads = h;
         pending = p;
      }
      if (seen == 0 && drawn.get(net.minecraft.core.component.DataComponents.PROFILE) != null) {
         uncaptured++;
         return false;
      }
      return result == null;
   }

   private static @Nullable PlayerHeadSpecialRenderer findHead(ItemModel model, int depth) {
      if (depth > 16) {
         return null;
      }
      if (model instanceof SpecialModelWrapper) {
         SpecialModelRenderer<?> r = ((SpecialModelWrapperAccessor)model).aeterna$specialRenderer();
         return r instanceof PlayerHeadSpecialRenderer head ? head : null;
      }
      if (model instanceof CompositeModel) {
         List<ItemModel> children = ((CompositeModelAccessor)model).aeterna$models();
         for (int i = 0, n = children.size(); i < n; i++) {
            PlayerHeadSpecialRenderer head = findHead(children.get(i), depth + 1);
            if (head != null) {
               return head;
            }
         }
      }
      return null;
   }

   public static String json() {
      return String.format(Locale.ROOT, "{\"captures\": %d, \"notLoaded\": %d, \"reopened\": %d, \"probes\": %d, \"uncaptured\": %d, \"headRoots\": %d}",
         captures, notLoaded, reopened, probes, uncaptured, HEAD_OF.size());
   }
}
