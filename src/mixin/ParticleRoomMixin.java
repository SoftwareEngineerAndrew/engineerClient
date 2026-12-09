package com.engineerclient.mixin;

import com.engineerclient.culling.TileRule;
import com.engineerclient.culling.ParticleRoom;
import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

// Room spans for the particle render cull (QuadParticleGroupMixin), recomputed only when a position field changed (ticks).
@Mixin(Particle.class)
public abstract class ParticleRoomMixin implements ParticleRoom {
    @Shadow protected double xo;
    @Shadow protected double zo;
    @Shadow protected double x;
    @Shadow protected double y;
    @Shadow protected double z;

    @Unique private long ec$kx;
    @Unique private long ec$kxo;
    @Unique private long ec$kz;
    @Unique private long ec$kzo;
    @Unique private int ec$sx = Integer.MIN_VALUE;
    @Unique private int ec$sz = Integer.MIN_VALUE;

    @Override
    public int ec$spanX() {
        long a = Double.doubleToRawLongBits(this.x);
        long b = Double.doubleToRawLongBits(this.xo);
        if (a != this.ec$kx || b != this.ec$kxo || this.ec$sx == Integer.MIN_VALUE) {
            this.ec$kx = a;
            this.ec$kxo = b;
            this.ec$sx = TileRule.pathSpan(this.xo, this.x);
        }
        return this.ec$sx;
    }

    @Override
    public int ec$spanZ() {
        long a = Double.doubleToRawLongBits(this.z);
        long b = Double.doubleToRawLongBits(this.zo);
        if (a != this.ec$kz || b != this.ec$kzo || this.ec$sz == Integer.MIN_VALUE) {
            this.ec$kz = a;
            this.ec$kzo = b;
            this.ec$sz = TileRule.pathSpan(this.zo, this.z);
        }
        return this.ec$sz;
    }

    @Override
    public double ec$x() {
        return this.x;
    }

    @Override
    public double ec$y() {
        return this.y;
    }

    @Override
    public double ec$z() {
        return this.z;
    }
}
