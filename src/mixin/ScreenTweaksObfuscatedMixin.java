package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.gui.ObfuscatedGlyphs;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Font.class)
public class ScreenTweaksObfuscatedMixin {

    @WrapOperation(method = "getGlyph(ILnet/minecraft/network/chat/Style;)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GlyphSource;getRandomGlyph(Lnet/minecraft/util/RandomSource;I)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;"))
    private BakedGlyph ec$scramble(GlyphSource source, RandomSource random, int width, Operation<BakedGlyph> op, @Local(ordinal = 0) BakedGlyph original) {
        BakedGlyph picked = ObfuscatedGlyphs.pick(source, random, width);
        return Visibility.obfuscatedGlyph(picked != null ? picked : op.call(source, random, width), original);
    }
}
