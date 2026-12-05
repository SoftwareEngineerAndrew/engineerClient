package com.engineerclient.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// ADS replays: at fast tick rate real client's teleport accept arrives many ticks late and moves before it are dropped -> replay self-accepts before next recorded move (as recorded client did within the tick).
@Mixin(ServerGamePacketListenerImpl.class)
public interface ServerTeleportAccessor {
    @Accessor("awaitingPositionFromClient")
    Vec3 ec_getAwaitingPosition();

    @Accessor("awaitingTeleport")
    int ec_getAwaitingTeleport();
}
