package com.engineerclient.mixin.core;
import com.adm.clickgui.settings.Setting; import com.adm.clickgui.settings.impl.NumberSetting; import com.engineerclient.pov.ShareFps; import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(value = NumberSetting.class, remap = false)
public class NumberSettingNoneMixin {
@Inject(method = "format", at = @At("RETURN"), cancellable = true, remap = false) private void ec$none(Number value, CallbackInfoReturnable<String> cir) { if (ShareFps.showsNone(((Setting<?>) (Object) this).getName(), value)) cir.setReturnValue("off"); } }
