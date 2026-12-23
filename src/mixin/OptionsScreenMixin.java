package adm.mixin;

import adm.features.screens.FastReload;
import adm.features.screens.Screens;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.repository.PackRepository;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {
    protected OptionsScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "applyPacks", at = @At("TAIL"))
    private void adm$closeToGameOnPackSwap(PackRepository repo, CallbackInfo ci) {
        if (Screens.hidesLoadingScreen()
            && this.minecraft != null
            && this.minecraft.level != null
            && FastReload.isReloading()) {
            this.minecraft.gui.setScreen(null);
        }
    }
}
