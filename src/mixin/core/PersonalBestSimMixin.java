package com.engineerclient.mixin.core;

import com.engineerclient.p3sim.P3Sim;
import com.engineerclient.terminals.TermTimes;
import com.adm.clickgui.settings.impl.MapSetting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// ADM believes P3 Sim = F7 boss -> splits/terminal times would save as PBs; shown, never stored.
@Pseudo
@Mixin(targets = "com.adm.utils.PersonalBest", remap = false)
public class PersonalBestSimMixin {
    @Shadow(remap = false) @SuppressWarnings("rawtypes") private MapSetting mapSetting;

    @ModifyArg(method = "time(Ljava/lang/String;FLjava/lang/String;Ljava/lang/String;Z)V",
        at = @At(value = "INVOKE", target = "Lcom/adm/utils/ChatUtilsKt;modMessage$default(Ljava/lang/Object;Ljava/lang/String;Lnet/minecraft/network/chat/Style;ILjava/lang/Object;)V"),
        index = 0, remap = false)
    private Object ec$twoDecimals(Object message) {
        String name = mapSetting == null ? "" : mapSetting.getName();
        return "TerminalPBs".equals(name) || "TermsimPBs".equals(name) ? TermTimes.format(message) : message;
    }

    @Inject(method = "set(Ljava/lang/String;F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ec$notInSim(CallbackInfo ci) {
        if (P3Sim.getInSim()) ci.cancel();
    }

    // Nothing stored -> every faster sim run prints "(New PB) Old PB was X"; PB capped at this run -> "(this time)".
    // Slot 2 is parameter `time` (float ordinal 0); local `oldPB` is float ordinal 1 (slot 6) at the 0th FSTORE.
    @ModifyVariable(method = "time(Ljava/lang/String;FLjava/lang/String;Ljava/lang/String;Z)V", at = @At(value = "STORE", ordinal = 0), ordinal = 1, remap = false)
    private float ec$noNewPb(float old, String name, float time, String unit, String message, boolean sendMessage) {
        return P3Sim.getInSim() ? Math.min(old, time) : old;
    }
}
