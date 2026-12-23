package adm.mixin;

import adm.features.screens.AdmEntityState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(LivingEntityRenderState.class)
public class LivingEntityRenderStateMixin implements AdmEntityState {
    @Unique
    private int adm$entityId = -1;

    @Override
    public int adm$entityId() {
        return this.adm$entityId;
    }

    @Override
    public void adm$setEntityId(int id) {
        this.adm$entityId = id;
    }
}
