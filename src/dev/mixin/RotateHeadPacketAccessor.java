package com.devgineerclient.mixin;

import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Head-turn packet's entity id; read on network thread (cf. MoveEntityPacketAccessor).
@Mixin(ClientboundRotateHeadPacket.class)
public interface RotateHeadPacketAccessor {

    @Accessor("entityId")
    int ec_getEntityId();
}
