package adm.features.performance;

import net.minecraft.network.protocol.Packet;

public interface AdmPacketEntry {
    Packet<?> adm$packet();
    void adm$handle();
}
