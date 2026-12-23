package adm.mixin;

import adm.features.performance.DungeonCull;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelExtractor.class)
public class DungeonEntityCullMixin {
    @Inject(method = "isEntityVisible", at = @At("HEAD"), cancellable = true)
    private void adm$cullHiddenRoomEntity(
        Entity entity,
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        float partialTick,
        long frameTime,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (DungeonCull.cullsEntity(entity)) {
            cir.setReturnValue(false);
        }
    }
}
