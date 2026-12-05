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

// No Enchant Glint (Visibility), items. These 2 ItemModels are the only setFoilType callers; hasFoil() false -> call skipped, layer stays NONE = glint-less, no second render path.
// redirect captures update()'s ItemDisplayContext (GUI slot vs hand vs ground: glint settings per context). hasFoil() elsewhere unchanged -> ADM terminal solvers (read component) unaffected.
// GUI items baked in GuiItemAtlas keyed by model identity (foil not in key) -> hidden branch appends marker so glint-less gets own slot (else Glint: Keep In Terminals can't restore); vanilla key untouched when off.
@Mixin({CuboidItemModelWrapper.class, SpecialModelWrapper.class})
public class ItemFoilMixin {

    // atlas key marker: layer drawn w/o glint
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
