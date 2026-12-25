package com.engineerclient.mixin;

import com.engineerclient.render.PackDisablerView;
import java.util.List;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// The pack list of every client resource reload: Pack Disabler's filtered view of the Hypixel server pack. Here and not on
// FilePackResources, which Polydium, ModernFix and quick-pack all mix into.
@Mixin(ReloadableResourceManager.class)
public class PackDisablerViewMixin {

    @ModifyArg(method = "createReload", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/packs/resources/MultiPackResourceManager;<init>(Lnet/minecraft/server/packs/PackType;Ljava/util/List;)V"), index = 1)
    private List<PackResources> ec$packDisablerView(PackType type, List<PackResources> packs) {
        return type == PackType.CLIENT_RESOURCES ? PackDisablerView.onClientReload(packs) : packs;
    }
}
