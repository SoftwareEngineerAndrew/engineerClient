package io.github.aeterna.mixin;

import io.github.aeterna.ItemAppearanceCache;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ItemStackRenderState.class)
abstract class ItemStackRenderStateCacheMixin implements ItemAppearanceCache.Holder {
   @Shadow
   ItemDisplayContext displayContext;

   @Unique
   private @Nullable ItemStack aeterna$resolvedFrom;

   @Unique
   private @Nullable ItemDisplayContext aeterna$resolvedContext;

   @Unique
   private @Nullable ItemStack aeterna$resolvedSource;

   @Unique
   private @Nullable Object aeterna$memo;

   @Override
   public @Nullable Object aeterna$memo() {
      return this.aeterna$memo;
   }

   @Override
   public void aeterna$setMemo(@Nullable Object memo) {
      this.aeterna$memo = memo;
   }

   @Override
   public @Nullable ItemStack aeterna$resolvedSource() {
      return this.aeterna$resolvedSource;
   }

   @Override
   public void aeterna$setResolvedSource(@Nullable ItemStack source) {
      this.aeterna$resolvedSource = source;
   }

   @Override
   public ItemDisplayContext aeterna$displayContext() {
      return this.displayContext;
   }

   @Override
   public @Nullable ItemStack aeterna$resolvedFrom() {
      return this.aeterna$resolvedFrom;
   }

   @Override
   public @Nullable ItemDisplayContext aeterna$resolvedContext() {
      return this.aeterna$resolvedContext;
   }

   @Override
   public void aeterna$setResolvedFrom(@Nullable ItemStack from, @Nullable ItemDisplayContext context) {
      this.aeterna$resolvedFrom = from;
      this.aeterna$resolvedContext = context;
      if (from == null) {
         this.aeterna$resolvedSource = null;
      }
   }
}
