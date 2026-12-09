package io.github.aeterna;

import io.github.aeterna.mixin.CompositeModelAccessor;
import io.github.aeterna.mixin.CuboidItemModelWrapperAccessor;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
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
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.MissingItemModel;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Change cache for held/worn item model resolution on live entity states. A resolution is reused only when the
// stack is unchanged AND its model tree reads nothing but the stack (no owner/level/time properties, no team tint);
// otherwise vanilla resolves every frame. Bow pull, crossbow charge, compass etc. always resolve live.
public final class ItemAppearanceCache {
   private static final IdentityHashMap<ItemModel, Boolean> STACK_ONLY = new IdentityHashMap<>();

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
      STACK_ONLY.clear();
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
   public static void record(ItemStackRenderState out, ItemStack item, ItemDisplayContext context) {
      if (!RenderStateCache.appearanceCaching()) {
         return;
      }
      Holder h = (Holder)out;
      if (item.isEmpty()) {
         h.aeterna$setResolvedFrom(null, null);
      } else if (isStackOnly(item)) {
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

   static boolean isStackOnly(ItemStack item) {
      Identifier modelId = item.get(DataComponents.ITEM_MODEL);
      if (modelId == null) {
         return true;
      }
      ItemModel model = Minecraft.getInstance().getModelManager().getItemModel(modelId);
      Boolean known = STACK_ONLY.get(model);
      if (known == null) {
         known = classify(model, 0);
         STACK_ONLY.put(model, known);
      }
      return known;
   }

   // Whitelist by exact class: anything unknown (select/conditional/range models, modded models) stays live.
   static boolean classify(ItemModel model, int depth) {
      if (depth > 16) {
         return false;
      }
      Class<?> type = model.getClass();
      if (type == CuboidItemModelWrapper.class) {
         for (ItemTintSource tint : ((CuboidItemModelWrapperAccessor)model).aeterna$tints()) {
            if (!isStackOnlyTint(tint)) {
               return false;
            }
         }
         return true;
      }
      if (type == CompositeModel.class) {
         List<ItemModel> children = ((CompositeModelAccessor)model).aeterna$models();
         for (int i = 0, n = children.size(); i < n; i++) {
            if (!classify(children.get(i), depth + 1)) {
               return false;
            }
         }
         return true;
      }
      return type == SpecialModelWrapper.class || type == MissingItemModel.class || type == EmptyModel.class;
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
