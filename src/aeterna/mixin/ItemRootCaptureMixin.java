package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.ItemRoots;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// The root's update in appendItemLayers: every hook on the model id / stack / lookup has run here (see ItemRoots).
// 26.3 javap: appendItemLayers holds one Identifier local (the item_model id after every wrap of ItemStack.get).
@Mixin(ItemModelResolver.class)
abstract class ItemRootCaptureMixin {
   @WrapWithCondition(
      method = "appendItemLayers",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/item/ItemModel;update(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/renderer/item/ItemModelResolver;Lnet/minecraft/world/item/ItemDisplayContext;Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/entity/ItemOwner;I)V"
      )
   )
   private boolean aeterna$root(
      ItemModel model, ItemStackRenderState out, ItemStack stack, ItemModelResolver resolver, ItemDisplayContext context, ClientLevel level,
      ItemOwner owner, int seed, @Local Identifier id
   ) {
      return !ItemRoots.intercept(model, out, stack, resolver, context, level, owner, seed, id);
   }
}
