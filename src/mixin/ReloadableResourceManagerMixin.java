package adm.mixin;

import adm.features.screens.FastReload;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Unit;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

@Mixin(ReloadableResourceManager.class)
public class ReloadableResourceManagerMixin {
    @Shadow @Final private PackType type;

    @Inject(method = "createReload", at = @At("HEAD"))
    private void adm$onCreateReload(
        Executor bg,
        Executor game,
        CompletableFuture<Unit> initial,
        List<PackResources> packs,
        CallbackInfoReturnable<ReloadInstance> cir
    ) {
        FastReload.onCreateReload(this.type, packs);
    }

    @Redirect(
        method = "createReload",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/SimpleReloadInstance;create(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/List;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;Ljava/util/concurrent/CompletableFuture;Z)Lnet/minecraft/server/packs/resources/ReloadInstance;"
        )
    )
    private ReloadInstance adm$createFastReload(
        ResourceManager manager,
        List<PreparableReloadListener> listeners,
        Executor bg,
        Executor game,
        CompletableFuture<Unit> initial,
        boolean profiled
    ) {
        return FastReload.createReloadInstance(this.type, manager, listeners, bg, game, initial, profiled);
    }
}
