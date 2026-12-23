package adm.mixin;

import adm.features.clutter.Clutter;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.EffectsInInventory;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Collection;

@Mixin(EffectsInInventory.class)
public class InventoryEffectsMixin {

    @WrapWithCondition(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/inventory/EffectsInInventory;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Ljava/util/Collection;IIIII)V")
    )
    private boolean adm$drawInventoryEffects(
        EffectsInInventory self, GuiGraphicsExtractor graphics, Collection<MobEffectInstance> effects,
        int x0, int yStep, int mouseX, int mouseY, int maxWidth
    ) {
        return !Clutter.hidesInventoryEffects();
    }

    // Keeping canSeeEffects false keeps the inventory centered when effects are hidden.
    @ModifyReturnValue(method = "canSeeEffects", at = @At("RETURN"))
    private boolean adm$canSeeEffects(boolean original) {
        return original && !Clutter.hidesInventoryEffects();
    }
}
