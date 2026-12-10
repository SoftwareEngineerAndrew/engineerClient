package com.engineerclient.mixin;

import com.engineerclient.render.CustomTextures;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(ModelManager.class)
public class ModelManagerMixin {
    @Shadow private Map<Identifier, ItemModel> bakedItemStackModels;

    @Inject(method = "apply", at = @At("TAIL"))
    private void ec$customTextures(CallbackInfo ci) {
        CustomTextures.reload(bakedItemStackModels.keySet());
    }
}
