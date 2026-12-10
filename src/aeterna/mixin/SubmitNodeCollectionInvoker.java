package io.github.aeterna.mixin;

import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// The name tag part factory submitNameTag calls; mixins that restyle tag text (NametagStyleMixin) modify its body.
@Mixin(SubmitNodeCollection.class)
public interface SubmitNodeCollectionInvoker {
   @Invoker("nameTag")
   static Submit aeterna$nameTag(
      Matrix4f pose, float x, float y, FormattedCharSequence text, int lightCoords, int color, int backgroundColor, DisplayMode mode
   ) {
      throw new AssertionError();
   }
}
