package com.devgineerclient.mixin;

import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// rel-move packet's entity id, read on network thread: Boss Recorder keeps only boss packets, stamped w/ server tick on arrival
// before game thread sees them; getEntity needs level, unsafe there
@Mixin(ClientboundMoveEntityPacket.class)
public interface MoveEntityPacketAccessor {

    @Accessor("entityId")
    int ec_getEntityId();
}
