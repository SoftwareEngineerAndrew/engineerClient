package adm.mixin;

import adm.features.screens.SkullCache;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.item.component.ResolvableProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

@Mixin(PlayerSkinRenderCache.class)
public class PlayerSkinRenderCacheMixin {
    @Inject(method = "getOrDefault", at = @At("HEAD"), cancellable = true)
    private void adm$instantCachedRenderInfo(ResolvableProfile profile, CallbackInfoReturnable<PlayerSkinRenderCache.RenderInfo> cir) {
        PlayerSkinRenderCache.RenderInfo ready = SkullCache.getReady(profile);
        if (ready != null) cir.setReturnValue(ready);
    }

    @Inject(method = "createLookup", at = @At("HEAD"), cancellable = true)
    private void adm$instantCreateLookup(ResolvableProfile profile, CallbackInfoReturnable<Supplier<PlayerSkinRenderCache.RenderInfo>> cir) {
        PlayerSkinRenderCache.RenderInfo ready = SkullCache.getReady(profile);
        if (ready != null) cir.setReturnValue(() -> ready);
    }

    @Inject(method = "lookup", at = @At("HEAD"), cancellable = true)
    private void adm$dedupeLookupHead(ResolvableProfile profile, CallbackInfoReturnable<CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>>> cir) {
        PlayerSkinRenderCache.RenderInfo ready = SkullCache.getReady(profile);
        if (ready != null) {
            cir.setReturnValue(CompletableFuture.completedFuture(Optional.of(ready)));
            return;
        }
        CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>> inFlight = SkullCache.getInFlight(profile);
        if (inFlight != null) {
            cir.setReturnValue(inFlight);
        }
    }

    @Inject(method = "lookup", at = @At("RETURN"))
    private void adm$recordLookupReturn(ResolvableProfile profile, CallbackInfoReturnable<CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>>> cir) {
        SkullCache.recordLookup(profile, cir.getReturnValue());
    }
}
