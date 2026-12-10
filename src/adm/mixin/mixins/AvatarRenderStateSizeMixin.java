package com.adm.mixin.mixins;

import com.adm.features.impl.render.PlayerSizeState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Player Size's per-state fields (PlayerSizeState). Written by the extract hook every frame, read at submit.
@Mixin(AvatarRenderState.class)
public class AvatarRenderStateSizeMixin implements PlayerSizeState {
    @Unique private float ec$sizeX = 1.0F;
    @Unique private float ec$sizeY = 1.0F;
    @Unique private float ec$sizeZ = 1.0F;
    @Unique private boolean ec$sized;
    // the raised name tag, cached by value: a pure function of nameTagAttachment and ec$sizeY, both in the replay key, so keying
    // these too only delays a replay by one frame after the tag first moves (written at submit, after that frame's key)
    @Unique private double ec$tagSrcX;
    @Unique private double ec$tagSrcY;
    @Unique private double ec$tagSrcZ;
    @Unique private float ec$tagSizeY;
    @Unique private @Nullable Vec3 ec$tag;

    @Override
    public void ec$setSize(float x, float y, float z) {
        ec$sizeX = x;
        ec$sizeY = y;
        ec$sizeZ = z;
        ec$sized = x != 1.0F || y != 1.0F || z != 1.0F;
    }

    @Override
    public boolean ec$sized() {
        return ec$sized;
    }

    @Override
    public float ec$sizeX() {
        return ec$sizeX;
    }

    @Override
    public float ec$sizeY() {
        return ec$sizeY;
    }

    @Override
    public float ec$sizeZ() {
        return ec$sizeZ;
    }

    @Override
    public @Nullable Vec3 ec$tag() {
        return ec$tag;
    }

    @Override
    public boolean ec$tagMatches(Vec3 source, float sizeY) {
        return ec$tag != null && source.x == ec$tagSrcX && source.y == ec$tagSrcY && source.z == ec$tagSrcZ && sizeY == ec$tagSizeY;
    }

    @Override
    public void ec$setTag(Vec3 source, float sizeY, Vec3 tag) {
        ec$tagSrcX = source.x;
        ec$tagSrcY = source.y;
        ec$tagSrcZ = source.z;
        ec$tagSizeY = sizeY;
        ec$tag = tag;
    }
}
