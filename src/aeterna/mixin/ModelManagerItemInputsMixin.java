package io.github.aeterna.mixin;

import io.github.aeterna.ItemModelInputs;
import io.github.aeterna.gui.GuiItemCache;
import java.util.Map;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The single hook on ModelManager.apply (ItemModelsApplied, PD13): classifies item model inputs when new baked models go live,
// drops every table keyed by an old model's identity, then hands the new ids to the listeners (Pack Disabler, Custom Textures).
// 26.3 verified with javap: private void apply(ModelManager$ReloadState); private Map<Identifier, ItemModel> bakedItemStackModels.
@Mixin(ModelManager.class)
abstract class ModelManagerItemInputsMixin {
   @Shadow
   private Map<Identifier, ItemModel> bakedItemStackModels;

   @Inject(method = "apply", at = @At("TAIL"))
   private void aeterna$classifyItemModels(CallbackInfo ci) {
      try {
         ItemModelInputs.precompute(this.bakedItemStackModels, GuiItemCache.NON_VISUAL);
      } catch (RuntimeException e) {
         // never break a resource reload: an unclassified model is classified lazily on first use instead
         ItemModelInputs.clear();
         io.github.aeterna.Aeterna.LOG.warn("[GUI][ITEM_MODEL_INPUTS] precompute failed, classifying lazily: {}", e.toString());
      }
      GuiItemCache.clear();
      io.github.aeterna.ItemRoots.clear();
      io.github.aeterna.ItemAppearanceCache.clear();
      io.github.aeterna.ItemModelMemo.clear();
      // P26: translatable sign lines resolve through the language this reload may have changed
      io.github.aeterna.SignTextMemo.invalidate();
      // P13: equipment layers are new objects after a reload
      io.github.aeterna.EquipmentLayerMemo.clear();
      io.github.aeterna.ItemModelsApplied.fire(this.bakedItemStackModels.keySet());
   }
}
