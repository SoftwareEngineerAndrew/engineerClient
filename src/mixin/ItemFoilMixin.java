package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// A false hasFoil() here skips setFoilType entirely, so only drawing changes; terminal solvers read the component, not the screen.
// GUI items are baked into GuiItemAtlas keyed by model identity without the foil type, so the hidden branch adds a marker
// to give glint-less items their own slot (otherwise Glint: Keep In Terminals couldn't bring the glint back).
@Mixin({CuboidItemModelWrapper.class, SpecialModelWrapper.class})
public class ItemFoilMixin {

    // Atlas key marker for a layer drawn without its glint.
    private static final String EC_GLINT_HIDDEN = "engineerclient:glint_hidden";

    @Redirect(
        method = "update",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;hasFoil()Z")
    )
    private boolean ec$noItemGlint(
        ItemStack foilStack,
        ItemStackRenderState renderState,
        ItemStack stack,
        ItemModelResolver resolver,
        ItemDisplayContext displayContext,
        ClientLevel level,
        ItemOwner owner,
        int seed
    ) {
        if (Visibility.INSTANCE.hidesGlint(displayContext)) {
            renderState.appendModelIdentityElement(EC_GLINT_HIDDEN);
            return false;
        }
        return foilStack.hasFoil();
    }
}
