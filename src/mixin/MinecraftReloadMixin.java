package adm.mixin;

import adm.features.screens.FastReload;
import adm.features.screens.Screens;
import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ResourceLoadStateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

@Mixin(Minecraft.class)
public abstract class MinecraftReloadMixin {
    @Shadow @Final private ReloadableResourceManager resourceManager;
    @Shadow @Final private PackRepository resourcePackRepository;
    @Shadow @Final private AtlasManager atlasManager;
    @Shadow @Final private TextureManager textureManager;
    @Shadow @Final private ResourceLoadStateTracker reloadStateTracker;
    @Shadow @Final private DownloadedPackSource downloadedPackSource;
    @Shadow private boolean gameLoadFinished;

    @Shadow private void rollbackResourcePacks(Throwable err, GameLoadCookie cookie) { throw new AssertionError(); }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void adm$awaitStage2BeforeWorld(ClientLevel level, CallbackInfo ci) {
        FastReload.awaitStage2((Minecraft) (Object) this);
    }

    @Inject(
        method = "reloadResourcePacks(ZLnet/minecraft/client/GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void adm$fastInGameReload(boolean isRecovery, GameLoadCookie cookie, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (!this.gameLoadFinished || isRecovery || cookie != null || !Screens.hidesLoadingScreen()) return;
        CompletableFuture<Void> fut = FastReload.startInGameReload(
            (Minecraft) (Object) this,
            this.resourcePackRepository,
            this.resourceManager,
            this.atlasManager,
            this.textureManager,
            this.reloadStateTracker,
            this.downloadedPackSource,
            err -> this.rollbackResourcePacks(err, null)
        );
        cir.setReturnValue(fut);
    }
}
