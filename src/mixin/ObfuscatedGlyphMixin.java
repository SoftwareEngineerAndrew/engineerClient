package adm.mixin;

import adm.features.clutter.Clutter;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Font.class)
public class ObfuscatedGlyphMixin {

    @WrapOperation(
        method = "getGlyph(ILnet/minecraft/network/chat/Style;)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GlyphSource;getRandomGlyph(Lnet/minecraft/util/RandomSource;I)Lnet/minecraft/client/gui/font/glyphs/BakedGlyph;")
    )
    private BakedGlyph adm$fixObfuscated(
        GlyphSource source, RandomSource random, int width, Operation<BakedGlyph> op, @Local(ordinal = 0) BakedGlyph original
    ) {
        BakedGlyph picked = Clutter.pickObfuscatedAscii(source, random, width);
        return Clutter.stabilizeObfuscated(picked != null ? picked : op.call(source, random, width), original);
    }
}
