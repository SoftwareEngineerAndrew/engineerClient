package com.devgineerclient.mixin;

import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Read on the network thread by the Boss Recorder's log.
@Mixin(ClientboundEntityEventPacket.class)
public interface EntityEventPacketAccessor {

    @Accessor("entityId")
    int ec_getEntityId();
}
