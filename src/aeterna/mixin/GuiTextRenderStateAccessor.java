package io.github.aeterna.mixin;

import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Content-hash inputs of a queued text element (GuiContentHasher). Separate from GuiTextRenderStateMixin, which the
// mixin plugin drops when Polydium's text cache is installed.
@Mixin(GuiTextRenderState.class)
public interface GuiTextRenderStateAccessor {
   @Accessor("font")
   Font aeterna$font();

   @Accessor("text")
   FormattedCharSequence aeterna$text();

   @Accessor("x")
   int aeterna$x();

   @Accessor("y")
   int aeterna$y();

   @Accessor("color")
   int aeterna$color();

   @Accessor("backgroundColor")
   int aeterna$backgroundColor();

   @Accessor("dropShadow")
   boolean aeterna$dropShadow();

   @Accessor("includeEmpty")
   boolean aeterna$includeEmpty();
}
