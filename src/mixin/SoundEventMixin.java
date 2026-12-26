package adm.mixin;

import adm.features.puzzles.CreeperBeams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class SoundEventMixin {
    @Inject(method = "handleSoundEvent", at = @At("HEAD"), cancellable = true)
    private void adm$onSoundEvent(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) return;
        if (adm.ec.features.puzzles.PuzzleSolvers.INSTANCE.getEnabled()) {
            adm.ec.features.puzzles.CreeperBeamsPuzzle.INSTANCE.onSound(packet);
        }
        if (CreeperBeams.onClientSound(packet)) {
            ci.cancel();
        }
    }
}
