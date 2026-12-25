package com.engineerclient.mixin;

import com.engineerclient.render.PackDisabler;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(GuiGraphicsExtractor.class)
public class TooltipStyleMixin {

    @ModifyVariable(method = "tooltip", at = @At("HEAD"), argsOnly = true)
    private Identifier ec$packDisabler(Identifier style) {
        return PackDisabler.tooltipStyle(style);
    }
}
