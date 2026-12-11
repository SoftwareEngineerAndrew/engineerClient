package io.github.aeterna.mixin;

import com.mojang.authlib.minecraft.UserApiService;
import io.github.aeterna.TextFilterMemo;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// P25 (TextFilterMemo): isTextFilteringEnabled's userProperties() is userPropertiesFuture.join() on a final field set once in the
// constructor (26.3 javap). Once one join has returned the future is complete and every later join returns the same object, so the
// memo is exact. Redirect (allocation-free): it runs per sign per frame (AbstractSignRenderer.extractRenderState, OBE's renderer).
@Mixin(Minecraft.class)
abstract class MinecraftTextFilterMemoMixin {
   @Shadow
   private UserApiService.UserProperties userProperties() {
      throw new AssertionError();
   }

   @Unique
   private UserApiService.UserProperties aeterna$userProperties;

   @Redirect(method = "isTextFilteringEnabled", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/client/Minecraft;userProperties()Lcom/mojang/authlib/minecraft/UserApiService$UserProperties;"))
   private UserApiService.UserProperties aeterna$memo(Minecraft self) {
      if (!TextFilterMemo.enabled) {
         return this.userProperties();
      }
      UserApiService.UserProperties p = this.aeterna$userProperties;
      if (p == null) {
         // blocks exactly as vanilla's first call would; once returned, the future is complete
         p = this.userProperties();
         this.aeterna$userProperties = p;
         TextFilterMemo.joins++;
      } else {
         TextFilterMemo.hits++;
      }
      return p;
   }
}
