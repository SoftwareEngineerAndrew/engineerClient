package adm.mixin;

import adm.features.clutter.Clutter;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderer.class)
public abstract class EntityCleanupMixin<T extends Entity> {

    @ModifyExpressionValue(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;displayFireAnimation()Z")
    )
    private boolean adm$hideEntityFire(boolean onFire) {
        return onFire && !Clutter.hidesEntityFire();
    }
}
