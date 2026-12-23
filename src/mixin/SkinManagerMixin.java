package adm.mixin;

import adm.features.screens.SkullCache;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.client.resources.SkinManager;
import net.minecraft.server.Services;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(SkinManager.class)
public class SkinManagerMixin {
    @Shadow @Final private Services services;

    @Unique
    private final ConcurrentHashMap<String, CompletableFuture<Optional<PlayerSkin>>> adm$byKey = new ConcurrentHashMap<>();

    @Unique
    private String adm$skinKey(GameProfile profile) {
        Property packed = this.services.sessionService().getPackedTextures(profile);
        if (packed == null) return null;
        String val = packed.value();
        if (val == null || val.isEmpty()) return null;
        String hash = SkullCache.textureHash(val);
        return hash != null ? hash : val;
    }

    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void adm$dedupeByTextureHead(GameProfile profile, CallbackInfoReturnable<CompletableFuture<Optional<PlayerSkin>>> cir) {
        String key = adm$skinKey(profile);
        if (key == null) return;
        CompletableFuture<Optional<PlayerSkin>> cached = this.adm$byKey.get(key);
        if (cached != null && !cached.isCompletedExceptionally()) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "get", at = @At("RETURN"))
    private void adm$dedupeByTextureReturn(GameProfile profile, CallbackInfoReturnable<CompletableFuture<Optional<PlayerSkin>>> cir) {
        String key = adm$skinKey(profile);
        if (key == null) return;
        CompletableFuture<Optional<PlayerSkin>> fut = cir.getReturnValue();
        if (fut == null) return;
        if (this.adm$byKey.putIfAbsent(key, fut) == null) {
            fut.whenComplete((opt, err) -> {
                if (err != null || opt == null || opt.isEmpty()) {
                    this.adm$byKey.remove(key, fut);
                }
            });
        }
    }
}
