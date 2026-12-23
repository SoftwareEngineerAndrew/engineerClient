package adm.mixin;

import adm.features.performance.FramePacer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
public class ClientChunkLightBypassMixin {
    @Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true)
    private void adm$skipLightDirtySection(LightLayer layer, SectionPos pos, CallbackInfo ci) {
        if (FramePacer.lightBypassOn()) {
            ci.cancel();
        }
    }
}
