package io.github.aeterna;

import io.github.aeterna.mixin.CompositeModelAccessor;
import io.github.aeterna.mixin.CuboidItemModelWrapperAccessor;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.color.item.Constant;
import net.minecraft.client.color.item.CustomModelDataSource;
import net.minecraft.client.color.item.Dye;
import net.minecraft.client.color.item.Firework;
import net.minecraft.client.color.item.GrassColorSource;
import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.color.item.Potion;
import net.minecraft.client.renderer.item.CompositeModel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.EmptyModel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.MissingItemModel;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// Change cache for held/worn item model resolution on live entity states. A resolution is reused only when the
// stack is unchanged AND its model tree reads nothing but the stack (no owner/level/time properties, no team tint);
// otherwise vanilla resolves every frame. Bow pull, crossbow charge, compass etc. always resolve live. A player head's
// resolution also reads the asynchronous skin cache (PlayerHeadSpecialRenderer.extractArgument = getOrDefault): it counts as
// stack-only only once that profile's skin lookup has finished (before that vanilla resolves it every frame, so the skin appears
// the frame it arrives). The single source of truth for "does this item's resolution depend on more than the stack".
public final class ItemAppearanceCache {
   public static final byte KIND_STACK_ONLY = 0;
   public static final byte KIND_DYNAMIC = 1;
   // stack-only once the stack's PROFILE skin lookup is done
   public static final byte KIND_PROFILE = 2;
   private static final IdentityHashMap<ItemModel, Byte> KINDS = new IdentityHashMap<>();
   // vanilla special renderers whose extractArgument reads nothing but the stack (pinned by ItemAppearanceCacheTest's bytecode
   // scan of net/minecraft/client/renderer/special); any other (modded) special renderer resolves every frame
   private static final java.util.Set<Class<?>> STACK_ONLY_SPECIAL = java.util.Set.of(
      net.minecraft.client.renderer.special.BannerSpecialRenderer.class,
      net.minecraft.client.renderer.special.BellSpecialRenderer.class,
      net.minecraft.client.renderer.special.BookSpecialRenderer.class,
      net.minecraft.client.renderer.special.ChestSpecialRenderer.class,
      net.minecraft.client.renderer.special.ConduitSpecialRenderer.class,
      net.minecraft.client.renderer.special.CopperGolemStatueSpecialRenderer.class,
      net.minecraft.client.renderer.special.DecoratedPotSpecialRenderer.class,
      net.minecraft.client.renderer.special.EndCubeSpecialRenderer.class,
      net.minecraft.client.renderer.special.ShieldSpecialRenderer.class,
      net.minecraft.client.renderer.special.ShulkerBoxSpecialRenderer.class,
      net.minecraft.client.renderer.special.SkullSpecialRenderer.class,
      net.minecraft.client.renderer.special.TridentSpecialRenderer.class
   );
   public static long profilePending;
   // tryReuse -> record of one resolution (render thread): was the stack's skin lookup done BEFORE vanilla resolved it
   private static boolean resolvingProfileDone;

   private ItemAppearanceCache() {
   }

   public interface Holder {
      ItemDisplayContext aeterna$displayContext();

      @Nullable ItemStack aeterna$resolvedFrom();

      @Nullable ItemDisplayContext aeterna$resolvedContext();

      void aeterna$setResolvedFrom(@Nullable ItemStack from, @Nullable ItemDisplayContext context);

      // The live ItemStack instance last resolved/matched (identity fast path; the copy above is the equality fallback).
      @Nullable ItemStack aeterna$resolvedSource();

      void aeterna$setResolvedSource(@Nullable ItemStack source);

      // ItemModelMemo's per-state record (decision path + stack it was resolved for); null until the first dynamic resolution.
      @Nullable Object aeterna$memo();

      void aeterna$setMemo(@Nullable Object memo);
   }

   public static void clear() {
      KINDS.clear();
   }

   // true = out already holds the resolution vanilla would produce; skip updateForLiving.
   public static boolean tryReuse(ItemStackRenderState out, ItemStack item, ItemDisplayContext context) {
      Holder h = (Holder)out;
      if (!RenderStateCache.appearanceCaching()) {
         if (h.aeterna$resolvedFrom() != null) {
            h.aeterna$setResolvedFrom(null, null);
         }
         return false;
      }
      ItemStack from = h.aeterna$resolvedFrom();
      boolean hit = canReuse(item.isEmpty(), out.isEmpty(), h.aeterna$displayContext(), from != null, h.aeterna$resolvedContext(), context)
         && (item.isEmpty() || from != null && sameStack(h, from, item));
      if (hit) {
         LiveStateStats.itemHits++;
      } else {
         LiveStateStats.itemMisses++;
         // sampled before vanilla resolves: a lookup finishing mid-resolution must not mark a default-skin result stack-only
         resolvingProfileDone = profileDone(item);
      }
      return hit;
   }

   // Identity first (no component walk, no ItemLore re-styling), equality on a new instance, then adopt it as source.
   private static boolean sameStack(Holder h, ItemStack from, ItemStack item) {
      if (item == h.aeterna$resolvedSource() && item.getCount() == from.getCount()) {
         return true;
      }
      if (ItemStack.matches(from, item)) {
         h.aeterna$setResolvedSource(item);
         return true;
      }
      return false;
   }

   // After vanilla resolved: remember the source only for stack-only models (copy is made once per change).
   public static void record(ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, LivingEntity entity) {
      if (!RenderStateCache.appearanceCaching()) {
         return;
      }
      Holder h = (Holder)out;
      if (item.isEmpty()) {
         h.aeterna$setResolvedFrom(null, null);
      } else if (isStackOnly(rootOf(resolver, item, context, entity), resolvingProfileDone)) {
         h.aeterna$setResolvedFrom(item.copy(), context);
         h.aeterna$setResolvedSource(item);
      } else {
         LiveStateStats.itemDynamic++;
         h.aeterna$setResolvedFrom(null, null);
      }
   }

   // Pure decision, pinned by RetainedArchitectureTest. clear() always resets displayContext to NONE and only a
   // resolution sets it back, so currentContext == recordedContext proves nothing cleared the state since we recorded.
   public static boolean canReuse(
      boolean itemEmpty, boolean outEmpty, Object currentContext, boolean hasRecord, @Nullable Object recordedContext, Object requestedContext
   ) {
      if (itemEmpty) {
         return outEmpty && currentContext == ItemDisplayContext.NONE;
      }
      return hasRecord && recordedContext == requestedContext && currentContext == requestedContext && requestedContext != ItemDisplayContext.NONE;
   }

   private static boolean profileDone(ItemStack item) {
      ResolvableProfile profile = item.isEmpty() ? null : com.engineerclient.render.PackDisabler.profile(item, item.get(DataComponents.PROFILE));
      return profile == null || Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone();
   }

   private static ItemRoots.Root rootOf(ItemModelResolver resolver, ItemStack item, ItemDisplayContext context, LivingEntity entity) {
      ClientLevel level = entity.level() instanceof ClientLevel cl ? cl : null;
      return ItemRoots.of(resolver, item, context, level, entity, entity.getId() + context.ordinal());
   }

   /** Is a non-empty stack's resolution in {@code context} (updateForTopItem's arguments) a function of the stack alone. */
   public static boolean isStackOnly(
      ItemModelResolver resolver, ItemStack item, ItemDisplayContext context, @Nullable Level level, @Nullable ItemOwner owner, int seed
   ) {
      return isStackOnly(ItemRoots.of(resolver, item, context, level, owner, seed), profileDone(item));
   }

   static boolean isStackOnly(ItemRoots.Root root, boolean profileDone) {
      ItemModel model = root.model;
      if (model == null) {
         return true;
      }
      Byte known = KINDS.get(model);
      if (known == null) {
         known = classifyKind(model, 0);
         KINDS.put(model, known);
      }
      if (known == KIND_PROFILE) {
         if (!profileDone) {
            profilePending++;
         }
         return profileDone;
      }
      return known == KIND_STACK_ONLY;
   }

   /** Unconditionally stack-only (ItemModelMemo leaves): a player head is not, its skin may still be loading. */
   static boolean classify(ItemModel model, int depth) {
      return classifyKind(model, depth) == KIND_STACK_ONLY;
   }

   // Whitelist by exact class: anything unknown (select/conditional/range models, modded models) stays live.
   public static byte classifyKind(ItemModel model, int depth) {
      if (depth > 16) {
         return KIND_DYNAMIC;
      }
      Class<?> type = model.getClass();
      if (type == CuboidItemModelWrapper.class) {
         for (ItemTintSource tint : ((CuboidItemModelWrapperAccessor)model).aeterna$tints()) {
            if (!isStackOnlyTint(tint)) {
               return KIND_DYNAMIC;
            }
         }
         return KIND_STACK_ONLY;
      }
      if (type == CompositeModel.class) {
         byte kind = KIND_STACK_ONLY;
         List<ItemModel> children = ((CompositeModelAccessor)model).aeterna$models();
         for (int i = 0, n = children.size(); i < n; i++) {
            byte k = classifyKind(children.get(i), depth + 1);
            if (k == KIND_DYNAMIC) {
               return KIND_DYNAMIC;
            }
            if (k == KIND_PROFILE) {
               kind = KIND_PROFILE;
            }
         }
         return kind;
      }
      if (type == SpecialModelWrapper.class) {
         return specialKind(((io.github.aeterna.mixin.SpecialModelWrapperAccessor)model).aeterna$specialRenderer().getClass());
      }
      return type == MissingItemModel.class || type == EmptyModel.class ? KIND_STACK_ONLY : KIND_DYNAMIC;
   }

   /** Pure, pinned by ItemAppearanceCacheTest: what a special renderer's extractArgument reads. */
   public static byte specialKind(Class<?> rendererClass) {
      if (rendererClass == net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer.class) {
         return KIND_PROFILE;
      }
      return STACK_ONLY_SPECIAL.contains(rendererClass) ? KIND_STACK_ONLY : KIND_DYNAMIC;
   }

   private static boolean isStackOnlyTint(ItemTintSource tint) {
      Class<?> type = tint.getClass();
      return type == Constant.class
         || type == Dye.class
         || type == Potion.class
         || type == Firework.class
         || type == CustomModelDataSource.class
         || type == GrassColorSource.class;
   }
}
