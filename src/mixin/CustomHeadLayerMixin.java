package adm.mixin;

import adm.features.screens.AdmEntityState;
import adm.features.screens.SkullCache;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.level.block.SkullBlock;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CustomHeadLayer.class)
public class CustomHeadLayerMixin {
    @Shadow @Final private PlayerSkinRenderCache playerSkinRenderCache;

    @Inject(method = "resolveSkullRenderType", at = @At("HEAD"), cancellable = true)
    private void adm$holdOrSkipPendingWornSkull(LivingEntityRenderState state, SkullBlock.Type type, CallbackInfoReturnable<RenderType> cir) {
        if (type == SkullBlock.Types.PLAYER && state != null && state.wornHeadProfile != null) {
            if (SkullCache.isPendingCustom(this.playerSkinRenderCache, state.wornHeadProfile)) {
                int entityId = ((AdmEntityState) state).adm$entityId();
                // Hold the last valid worn skull frame (e.g. during animated skin / helmet swaps)
                // instead of flashing invisible or Steve. Returns null only if none seen yet.
                cir.setReturnValue(SkullCache.getLastWornSkull(entityId));
            }
        }
    }

    @Inject(method = "resolveSkullRenderType", at = @At("RETURN"))
    private void adm$recordResolvedWornSkull(LivingEntityRenderState state, SkullBlock.Type type, CallbackInfoReturnable<RenderType> cir) {
        if (type == SkullBlock.Types.PLAYER && state != null && state.wornHeadProfile != null) {
            RenderType rt = cir.getReturnValue();
            if (rt != null && !SkullCache.isPendingCustom(this.playerSkinRenderCache, state.wornHeadProfile)) {
                int entityId = ((AdmEntityState) state).adm$entityId();
                SkullCache.setLastWornSkull(entityId, rt);
            }
        }
    }
}
