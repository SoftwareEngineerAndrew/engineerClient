package adm.mixin;

import adm.features.performance.FramePacer;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.BitSet;
import java.util.Iterator;

@Mixin(ClientPacketListener.class)
public class LightPacketBypassMixin {
    @WrapWithCondition(
        method = "applyLightData",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;readSectionList(IILnet/minecraft/world/level/lighting/LevelLightEngine;Lnet/minecraft/world/level/LightLayer;Ljava/util/BitSet;Ljava/util/BitSet;Ljava/util/Iterator;Z)V"
        )
    )
    private boolean adm$skipReadSectionList(
        ClientPacketListener self,
        int x,
        int z,
        LevelLightEngine lightEngine,
        LightLayer layer,
        BitSet yMask,
        BitSet emptyYMask,
        Iterator<byte[]> updates,
        boolean trustEdges
    ) {
        // Keep applyLightData running through setLightEnabled + RETURN so Sodium's onLightDataReceived
        // marks chunks as having light data while still skipping light array unpacking when Fullbright is on.
        return !FramePacer.lightBypassOn();
    }
}
