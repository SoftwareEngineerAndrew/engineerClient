package io.github.aeterna;

import com.mojang.serialization.MapCodec;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty;
import net.minecraft.client.renderer.item.properties.conditional.ItemModelPropertyTest;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

// ItemNameTagEngineTest stubs in Java: vanilla node updates are driven with no stack / resolver, which the jspecify-strict Kotlin
// overrides would reject.
final class MemoStubs {
   private MemoStubs() {
   }

   static final class Leaf implements ItemModel {
      int hits;

      @Override
      public void update(
         ItemStackRenderState output, ItemStack item, ItemModelResolver resolver, ItemDisplayContext displayContext, ClientLevel level, ItemOwner owner, int seed
      ) {
         this.hits++;
      }
   }

   static final class RangeValue implements RangeSelectItemModelProperty {
      float value;

      @Override
      public float get(ItemStack itemStack, ClientLevel level, ItemOwner owner, int seed) {
         return this.value;
      }

      @Override
      public MapCodec<? extends RangeSelectItemModelProperty> type() {
         throw new UnsupportedOperationException();
      }
   }

   static final class Cond implements ItemModelPropertyTest {
      boolean value;

      @Override
      public boolean get(ItemStack itemStack, ClientLevel level, LivingEntity owner, int seed, ItemDisplayContext displayContext) {
         return this.value;
      }
   }

   static void update(ItemModel model, ItemStackRenderState out) {
      model.update(out, null, null, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, null, null, 0);
   }
}
