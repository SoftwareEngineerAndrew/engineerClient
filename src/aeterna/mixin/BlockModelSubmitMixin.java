package io.github.aeterna.mixin;
import io.github.aeterna.*; import io.github.aeterna.residency.SkullBlockResident; import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Submit.class)
abstract class BlockModelSubmitMixin implements HintHolder {
   @Unique private VertexReplay.@Nullable Hint aeterna$hint;
   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$takeHint(CallbackInfo ci) { this.aeterna$hint = VertexReplay.pending; }
   @Override public VertexReplay.@Nullable Hint aeterna$hint() { return this.aeterna$hint; }
   @Override public @Nullable SkullBlockResident aeterna$skull() { return null; }
}
