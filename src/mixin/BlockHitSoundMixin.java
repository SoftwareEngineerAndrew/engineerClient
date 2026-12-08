package com.engineerclient.mixin;
import com.engineerclient.visual.Sounds; import net.minecraft.client.multiplayer.ClientLevel; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ClientLevel.class)
public class BlockHitSoundMixin {
@Inject(method = "playBreakingSound", at = @At("HEAD"), cancellable = true) private void ec$muteBlockHit(CallbackInfo ci) { if (Sounds.mutesBlockHits()) ci.cancel(); } }
