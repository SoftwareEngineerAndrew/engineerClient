package com.engineerclient.mixin;
import com.engineerclient.chat.ChatHider; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyExpressionValue; import java.util.List;
import net.minecraft.client.gui.components.ChatComponent; import net.minecraft.client.multiplayer.chat.*; import net.minecraft.network.chat.Component; import net.minecraft.network.chat.MessageSignature;
import net.minecraft.util.FormattedCharSequence; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ChatComponent.class)
public class ChatComponentMixin {
@Shadow @Final private List<GuiMessage> allMessages; @Shadow @Final private List<GuiMessage.Line> trimmedMessages;
@Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), cancellable = true)
private void ec$hide(Component contents, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag, CallbackInfo ci) { try { if (ChatHider.INSTANCE.hides(contents, allMessages, trimmedMessages)) ci.cancel(); } catch (Throwable ignored) {} }
@ModifyConstant(method = {"addMessageToQueue", "addMessageToDisplayQueue"}, constant = @Constant(intValue = 100)) private int ec$chatLimit(int vanilla) { return Visibility.INSTANCE.chatLimit(vanilla); }
@Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), cancellable = true)
private void ec$hideEmpty(Component contents, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag, CallbackInfo ci) { if (contents != null && Visibility.INSTANCE.hides(contents)) ci.cancel(); }
@ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
private Component ec$compact(Component contents) { return (contents == null || !Visibility.INSTANCE.compactOn()) ? contents : Visibility.INSTANCE.compact(contents, allMessages, trimmedMessages); }
@ModifyExpressionValue(method = "addMessageToDisplayQueue", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/chat/GuiMessage;splitLines(Lnet/minecraft/client/gui/Font;I)Ljava/util/List;"))
private List<FormattedCharSequence> ec$dropBlankLines(List<FormattedCharSequence> lines) { return Visibility.dropBlankLines(lines); }
}
