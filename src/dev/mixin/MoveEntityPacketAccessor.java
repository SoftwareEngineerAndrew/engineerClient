package com.devgineerclient.mixin;

import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Read on the network thread, where getEntity isn't safe.
@Mixin(ClientboundMoveEntityPacket.class)
public interface MoveEntityPacketAccessor {

    @Accessor("entityId")
    int ec_getEntityId();
}
