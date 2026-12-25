package adm.mixin;

import adm.features.performance.AdmPacketEntry;
import adm.features.performance.FramePacer;
import adm.features.performance.PerfMonitor;
import io.github.aeterna.gui.HudVersions;
import net.minecraft.network.PacketProcessor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.Queue;

@Mixin(PacketProcessor.class)
public class PacketQueueMixin {
    @Shadow @Final private Queue<?> packetsToBeHandled;
    @Shadow private boolean closed;

    @Unique
    private final ArrayDeque<AdmPacketEntry> adm$deferred = new ArrayDeque<>(64);

    @Inject(method = "processQueuedPackets", at = @At("HEAD"), cancellable = true)
    private void adm$pacedDrain(CallbackInfo ci) {
        if (Thread.currentThread() != PerfMonitor.renderThread) return;
        PerfMonitor.beginStage(PerfMonitor.RAW_PACKETS);
        if (!FramePacer.pacingOn() && this.adm$deferred.isEmpty()) {
            return; // Vanilla loop runs untouched; RETURN inject ends stage.
        }
        ci.cancel();
        try {
            if (this.closed) {
                this.adm$deferred.clear();
                FramePacer.updateDeferredQueue(0);
                return;
            }
            // 1. Drain ALL latency-critical packets immediately (0ms added latency);
            //    only distant bulk chunk load/unload packets enter adm$deferred.
            Object raw;
            while (!this.closed && (raw = this.packetsToBeHandled.poll()) != null) {
                AdmPacketEntry entry = (AdmPacketEntry) raw;
                Packet<?> pkt = entry.adm$packet();
                if (pkt instanceof ClientboundLoginPacket || pkt instanceof ClientboundRespawnPacket) {
                    this.adm$deferred.clear();
                }
                if (FramePacer.shouldDeferPacket(pkt)) {
                    this.adm$deferred.addLast(entry);
                } else {
                    HudVersions.packetHandled();
                    entry.adm$handle();
                }
            }
            // 2. Spread deferred distant chunks across frames under a tight microsecond budget
            //    (always processing at least 1 per frame so chunks never starve).
            if (!this.closed && !this.adm$deferred.isEmpty()) {
                long budget = FramePacer.chunkBudgetNs();
                long start = System.nanoTime();
                int processed = 0;
                while (!this.closed && !this.adm$deferred.isEmpty()) {
                    AdmPacketEntry entry = this.adm$deferred.pollFirst();
                    HudVersions.packetHandled();
                    entry.adm$handle();
                    processed++;
                    FramePacer.recordPacedChunk(this.adm$deferred.size());
                    if (processed >= 1 && (System.nanoTime() - start) >= budget) {
                        break;
                    }
                }
            }
            FramePacer.updateDeferredQueue(this.adm$deferred.size());
        } finally {
            PerfMonitor.endStage(PerfMonitor.RAW_PACKETS);
        }
    }

    @Inject(method = "processQueuedPackets", at = @At("RETURN"))
    private void adm$perfPktsEnd(CallbackInfo ci) {
        PerfMonitor.endStage(PerfMonitor.RAW_PACKETS);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void adm$clearDeferredOnClose(CallbackInfo ci) {
        this.adm$deferred.clear();
        FramePacer.updateDeferredQueue(0);
    }
}
