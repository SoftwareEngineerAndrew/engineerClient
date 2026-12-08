package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.sugar.Local; import com.mojang.blaze3d.vertex.VertexConsumer; import io.github.aeterna.NameTagReplay; import net.minecraft.client.gui.Font.DisplayMode; import net.minecraft.client.gui.font.TextRenderable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer")
abstract class TextGlyphRendererMixin {
   @Shadow private DisplayMode displayMode;

   @ModifyVariable(method = "acceptRenderable", at = @At("STORE"), ordinal = 0)
   private VertexConsumer aeterna$noteBuffer(VertexConsumer c, @Local(argsOnly = true) TextRenderable r) {
      if (NameTagReplay.isCapturing()) NameTagReplay.beginWrite(r.renderType(this.displayMode), c);
      else if (!NameTagReplay.IFAST_LOADED) NameTagReplay.noteDirectWrite();
      return c;
   }

   @Inject(method = "acceptRenderable", at = @At("RETURN"))
   private void aeterna$noteVertices(TextRenderable r, CallbackInfo ci) { if (NameTagReplay.isCapturing()) NameTagReplay.endWrite(); }
}
