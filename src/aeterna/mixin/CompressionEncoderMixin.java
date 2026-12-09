package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.NetTuning;
import java.util.zip.Deflater;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompressionEncoder.class)
abstract class CompressionEncoderMixin {
   @Shadow
   @Final
   private Deflater deflater;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$useFastCompression(int threshold, CallbackInfo ci) {
      if (Aeterna.enabled && Aeterna.fastPacketCompression) {
         this.deflater.setLevel(Deflater.BEST_SPEED);
         NetTuning.encodersFast.incrementAndGet();
      } else {
         NetTuning.encodersDefault.incrementAndGet();
      }
   }
}
