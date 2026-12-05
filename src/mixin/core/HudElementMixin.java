package com.engineerclient.mixin.core;

import com.engineerclient.CoreHuds;
import com.adm.clickgui.settings.impl.HUDSetting;
import com.adm.features.Module;
import kotlin.Pair;
import kotlin.jvm.functions.Function2;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// ADM HUDs made by Module.HUD from draw fn (Compose HUD layer calls to draw+size). Swapped for CoreHuds wrapper at creation -> Hide Health/Mana Above % + Engineer Splits look reach ADM modules' elements untouched
@Mixin(value = Module.class, remap = false)
public class HudElementMixin {

    @ModifyVariable(method = "HUD", at = @At("HEAD"), argsOnly = true, remap = false)
    private Function2<GuiGraphicsExtractor, Boolean, Pair<Integer, Integer>> ec$wrap(Function2<GuiGraphicsExtractor, Boolean, Pair<Integer, Integer>> block) {
        return CoreHuds.wrap(block);
    }

    @Inject(method = "HUD", at = @At("RETURN"), remap = false)
    private void ec$made(CallbackInfoReturnable<HUDSetting> cir) {
        CoreHuds.made(cir.getReturnValue());
    }
}
