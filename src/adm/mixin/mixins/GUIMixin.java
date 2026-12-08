package com.adm.mixin.mixins;
import com.adm.events.ScreenCloseEvent; import com.adm.events.ScreenEvent; import com.adm.events.core.EventBus; import net.minecraft.client.gui.Gui; import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Gui.class)
public class GUIMixin {
@Inject(method = "setScreen", at = @At("TAIL")) private void setScreen(Screen screen, CallbackInfo ci) {
if (screen != null) { if (EventBus.hasListeners(ScreenEvent.Open.class)) new ScreenEvent.Open(screen).postAndCatch(); } else if (EventBus.hasListeners(ScreenCloseEvent.class)) { ScreenCloseEvent.INSTANCE.postAndCatch(); }
}
}
