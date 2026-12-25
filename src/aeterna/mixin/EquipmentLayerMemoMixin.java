package io.github.aeterna.mixin;

import io.github.aeterna.EquipmentLayerMemo;
import java.util.function.Function;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// P13 (EquipmentLayerMemo): identity answers for the layer texture lookup and the armor render types. Allocation-free Redirects
// (per armor layer per entity per frame); coexist with ArmorFoilMixin's hasFoil Redirect (a different call).
@Mixin(EquipmentLayerRenderer.class)
abstract class EquipmentLayerMemoMixin {
   private static final String RENDER_LAYERS =
      "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)V";

   // ordinal 0 = layerTextureLookup (javap @177; @268 is the trim lookup)
   @SuppressWarnings({"rawtypes"})
   @Redirect(method = RENDER_LAYERS, at = @At(value = "INVOKE", target = "Ljava/util/function/Function;apply(Ljava/lang/Object;)Ljava/lang/Object;", ordinal = 0))
   private Object aeterna$layerTexture(Function lookup, Object key) {
      return EquipmentLayerMemo.texture(lookup, key);
   }

   @Redirect(method = RENDER_LAYERS, at = @At(value = "INVOKE",
      target = "Lnet/minecraft/client/renderer/rendertype/RenderTypes;armorCutoutNoCullGlint(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;"))
   private RenderType aeterna$glint(Identifier id) {
      return EquipmentLayerMemo.cutout(id, true);
   }

   @Redirect(method = RENDER_LAYERS, at = @At(value = "INVOKE",
      target = "Lnet/minecraft/client/renderer/rendertype/RenderTypes;armorCutoutNoCull(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;"))
   private RenderType aeterna$cutout(Identifier id) {
      return EquipmentLayerMemo.cutout(id, false);
   }
}
