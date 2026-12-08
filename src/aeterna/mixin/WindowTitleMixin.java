package io.github.aeterna.mixin;
import com.mojang.blaze3d.platform.Window; import io.github.aeterna.Aeterna; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
abstract class WindowTitleMixin {
   @Unique private @Nullable String aeterna$lastTitle;

   @Inject(method = "setTitle", at = @At("HEAD"), cancellable = true)
   private void aeterna$dedupSetTitle(String title, CallbackInfo ci) {
      if (Aeterna.enabled && Aeterna.cacheWindowTitle && title.equals(this.aeterna$lastTitle)) { ci.cancel(); return; }
      this.aeterna$lastTitle = title;
   }
}
