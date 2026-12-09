package com.adm.mixin.mixins;

import com.adm.events.MessageSentEvent;
import com.adm.events.core.PostGuard;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatScreen.class)
public class ChatScreenMixin {

    @Inject(method = "handleChatInput", at = @At("HEAD"), cancellable = true)
    private void onSendMessage(String msg, boolean addToRecent, CallbackInfo ci) {
        if (PostGuard.wants(MessageSentEvent.class) && new MessageSentEvent(msg).postAndCatch()) ci.cancel();
    }
}
