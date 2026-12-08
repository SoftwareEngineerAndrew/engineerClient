package com.devgineerclient.mixin;
import com.devgineerclient.recorder.*; import java.util.Set; import net.minecraft.client.Minecraft; import net.minecraft.client.multiplayer.*; import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.*; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
@Inject(method = "handleCommands(Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket;)V", at = @At("RETURN"), require = 0, expect = 0)
private void dc$commandsApplied(ClientboundCommandsPacket packet, CallbackInfo ci) { try { PacketDecode.commandsApplied((ClientPacketListener) (Object) this); } catch (Throwable ignored) {} }
@Inject(method = "handleEntityPositionSync", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;snapTo(Lnet/minecraft/world/phys/Vec3;FF)V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void dc$recSyncSnap(ClientboundEntityPositionSyncPacket packet, CallbackInfo ci) {
if (!EntityCapture.movesOn) return;
try { ClientLevel level = Minecraft.getInstance().level; Entity e = level == null ? null : level.getEntity(packet.id()); if (e != null) EntityCapture.onSnap(e); } catch (Throwable ignored) {}
}
@Inject(method = "setValuesFromPositionPacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setXRot(F)V", shift = At.Shift.AFTER), require = 0, expect = 0)
private static void dc$recTeleportSet(PositionMoveRotation values, Set<Relative> relatives, Entity e, boolean interpolate, CallbackInfoReturnable<Boolean> cir) { if (EntityCapture.movesOn) try { EntityCapture.onSnap(e); } catch (Throwable ignored) {} }
@Inject(method = "handleMapItemData(Lnet/minecraft/network/protocol/game/ClientboundMapItemDataPacket;)V", at = @At("TAIL"), require = 0, expect = 0)
private void dc$mapApplied(ClientboundMapItemDataPacket packet, CallbackInfo ci) { try { WorldCapture.mapApplied(packet); } catch (Throwable ignored) {} }
}
