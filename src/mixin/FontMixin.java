package com.engineerclient.mixin;
import com.engineerclient.render.StreamerText; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.*; import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.llamalad7.mixinextras.sugar.Local; import io.github.aeterna.gui.ObfuscatedGlyphs; import net.minecraft.client.gui.*;
import net.minecraft.client.gui.font.glyphs.BakedGlyph; import net.minecraft.locale.Language; import net.minecraft.network.chat.FormattedText; import net.minecraft.util.*;
import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*;
@Mixin(Font.class)
public abstract class FontMixin {
@Shadow public abstract int width(FormattedCharSequence text);
@WrapOperation(method = "getGlyph(ILnet/minecraft/network/chat/Style;)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GlyphSource;getRandomGlyph(Lnet/minecraft/util/RandomSource;I)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;"))
private BakedGlyph ec$scramble(GlyphSource source, RandomSource random, int width, Operation<BakedGlyph> op, @Local(ordinal = 0) BakedGlyph original) {
    BakedGlyph picked = ObfuscatedGlyphs.pick(source, random, width);
    return Visibility.obfuscatedGlyph(picked != null ? picked : op.call(source, random, width), original);
}
@ModifyVariable(method = "prepareText(Ljava/lang/String;FFIZI)Lnet/minecraft/client/gui/Font$PreparedText;", at = @At("HEAD"), argsOnly = true) private String ec$prepareString(String text) { return StreamerText.active ? StreamerText.rewrite(text) : text; }
@ModifyVariable(method = "prepareText(Lnet/minecraft/util/FormattedCharSequence;FFIZZI)Lnet/minecraft/client/gui/Font$PreparedText;", at = @At("HEAD"), argsOnly = true)
private FormattedCharSequence ec$prepareSeq(FormattedCharSequence text) { return StreamerText.active ? StreamerText.rewrite(text) : text; }
@ModifyVariable(method = "width(Ljava/lang/String;)I", at = @At("HEAD"), argsOnly = true) private String ec$widthString(String text) { return StreamerText.active ? StreamerText.rewrite(text) : text; }
@ModifyVariable(method = "width(Lnet/minecraft/util/FormattedCharSequence;)I", at = @At("HEAD"), argsOnly = true) private FormattedCharSequence ec$widthSeq(FormattedCharSequence text) { return StreamerText.active ? StreamerText.rewrite(text) : text; }
@ModifyReturnValue(method = "width(Lnet/minecraft/network/chat/FormattedText;)I", at = @At("RETURN"))
private int ec$widthText(int width, FormattedText text) { return (!StreamerText.active || !StreamerText.changes(text)) ? width : width(Language.getInstance().getVisualOrder(text)); }
}
