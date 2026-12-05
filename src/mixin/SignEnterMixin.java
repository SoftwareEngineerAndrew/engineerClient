package com.engineerclient.mixin;

import com.engineerclient.misc.RandomStuff;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// RandomStuff "Enter Confirms Sign" (signEnterFinishes): Hypixel text input (Bazaar/AH search, rename, amount) = sign, only line 1 read -> Enter = Done.
// onClose() is exactly Done's path (onClose -> onDone -> setScreen(null)); vanilla removed() sends lines. Nothing sent here.
@Mixin(AbstractSignEditScreen.class)
public class SignEnterMixin {

    @Inject(method = "keyPressed(Lnet/minecraft/client/input/KeyEvent;)Z", at = @At("HEAD"), cancellable = true)
    private void ec$enterFinishesSign(KeyEvent keyEvent, CallbackInfoReturnable<Boolean> cir) {
        if (keyEvent.hasShiftDown() || !RandomStuff.INSTANCE.signEnterFinishes(keyEvent.key())) return;
        ((AbstractSignEditScreen) (Object) this).onClose();
        cir.setReturnValue(true);
    }
}
