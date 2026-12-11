package io.github.aeterna.mixin;

import io.github.aeterna.EquipmentLayerMemo;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

// P13: reads LayerTextureKey's two record fields for EquipmentLayerMemo
@Mixin(targets = "net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer$LayerTextureKey")
abstract class EquipmentLayerKeyAccessor implements EquipmentLayerMemo.KeyAccess {
   @Shadow @Final private EquipmentClientInfo.LayerType layerType;
   @Shadow @Final private EquipmentClientInfo.Layer layer;

   @Override
   public Object aeterna$layer() {
      return this.layer;
   }

   @Override
   public Enum<?> aeterna$layerType() {
      return this.layerType;
   }
}
