package com.adm.mixin.mixins;

import com.adm.features.impl.render.PlayerSizeMemo;
import net.minecraft.client.player.AbstractClientPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Player Size's per-player memo (PlayerSizeMemo): the resolved size and the key it was resolved at. Render thread only.
@Mixin(AbstractClientPlayer.class)
public class AbstractClientPlayerSizeMixin implements PlayerSizeMemo {
    @Unique private boolean ec$resolved;
    @Unique private long ec$sizeKey;
    @Unique private float ec$memoX = 1.0F;
    @Unique private float ec$memoY = 1.0F;
    @Unique private float ec$memoZ = 1.0F;

    @Override
    public boolean ec$resolved() {
        return ec$resolved;
    }

    @Override
    public long ec$sizeKey() {
        return ec$sizeKey;
    }

    @Override
    public float ec$memoX() {
        return ec$memoX;
    }

    @Override
    public float ec$memoY() {
        return ec$memoY;
    }

    @Override
    public float ec$memoZ() {
        return ec$memoZ;
    }

    @Override
    public void ec$setMemo(long key, float x, float y, float z) {
        ec$resolved = true;
        ec$sizeKey = key;
        ec$memoX = x;
        ec$memoY = y;
        ec$memoZ = z;
    }
}
