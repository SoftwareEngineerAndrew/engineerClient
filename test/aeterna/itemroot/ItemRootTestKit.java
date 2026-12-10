package net.minecraft.client.renderer.item;

import io.github.aeterna.ItemAppearanceCache;
import io.github.aeterna.ItemRoots;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// In this package for ItemStackRenderState.displayContext (package-private), which the Holder test state reports.
public final class ItemRootTestKit {
   private ItemRootTestKit() {
   }

   /**
    * ItemModelResolver.appendItemLayers as woven in game: a mod's @WrapOperation on ItemStack.get(ITEM_MODEL) swapping the id
    * (like packdisabler's MixinItemModelResolver), then ItemRootCaptureMixin's condition at the root's update.
    */
   public static final class ModResolver extends ItemModelResolver {
      public final Map<Identifier, ItemModel> models = new HashMap<>();
      public Function<ItemStack, @Nullable Identifier> hook = stack -> null;
      public int hookCalls;

      public ModResolver() {
         super(null);
      }

      @Override
      public void appendItemLayers(ItemStackRenderState out, ItemStack stack, ItemDisplayContext context, @Nullable Level level, @Nullable ItemOwner owner, int seed) {
         Identifier id = stack.get(DataComponents.ITEM_MODEL);
         this.hookCalls++;
         Identifier swapped = this.hook.apply(stack);
         if (swapped != null) {
            id = swapped;
         }
         if (id == null) {
            return;
         }
         out.setOversizedInGui(false);
         ItemModel model = this.models.get(id);
         ClientLevel cl = level instanceof ClientLevel c ? c : null;
         if (!ItemRoots.intercept(model, out, stack, this, context, cl, owner, seed, id)) {
            model.update(out, stack, this, context, cl, owner, seed);
         }
      }
   }

   /** A leaf no cache may reuse (unknown class = dynamic): counts its updates, i.e. its property evaluations. */
   public static final class CountingModel implements ItemModel {
      public int updates;

      @Override
      public void update(ItemStackRenderState out, ItemStack stack, ItemModelResolver resolver, ItemDisplayContext context, @Nullable ClientLevel level, @Nullable ItemOwner owner, int seed) {
         this.updates++;
         out.appendModelIdentityElement(this);
      }
   }

   /** A held-item render state as ItemAppearanceCache's mixin makes it. */
   public static final class HolderState extends TrackingItemStackRenderState implements ItemAppearanceCache.Holder {
      private @Nullable ItemStack from;
      private @Nullable ItemDisplayContext fromContext;
      private @Nullable ItemStack source;
      private @Nullable Object memo;
      private int generation;
      private int sourceVersion = -1;

      @Override
      public int aeterna$resolvedSourceVersion() {
         return this.sourceVersion;
      }

      @Override
      public int aeterna$resolvedGeneration() {
         return this.generation;
      }

      @Override
      public ItemDisplayContext aeterna$displayContext() {
         return this.displayContext;
      }

      @Override
      public @Nullable ItemStack aeterna$resolvedFrom() {
         return this.from;
      }

      @Override
      public @Nullable ItemDisplayContext aeterna$resolvedContext() {
         return this.fromContext;
      }

      @Override
      public void aeterna$setResolvedFrom(@Nullable ItemStack from, @Nullable ItemDisplayContext context) {
         this.from = from;
         this.fromContext = context;
         this.generation = io.github.aeterna.ItemRoots.generation;
      }

      @Override
      public @Nullable ItemStack aeterna$resolvedSource() {
         return this.source;
      }

      @Override
      public void aeterna$setResolvedSource(@Nullable ItemStack source) {
         this.source = source;
         this.sourceVersion = source == null ? -1 : io.github.aeterna.ItemRoots.componentVersion(source);
      }

      @Override
      public @Nullable Object aeterna$memo() {
         return this.memo;
      }

      @Override
      public void aeterna$setMemo(@Nullable Object memo) {
         this.memo = memo;
      }
   }
}
