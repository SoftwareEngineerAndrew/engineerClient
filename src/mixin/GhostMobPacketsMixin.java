package com.engineerclient.mixin;

import com.engineerclient.dungeon.GhostMobs;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Ghost Mobs: every server packet about an entity stamps it as heard. RETURN only: the netty-thread pass of each handler throws
// out of ensureRunningOnSameThread before returning, so these run once, on the client thread. The 1210 scan of 522 lossless
// captures: a mob coming back into range always resumes with rotate_head (3,464 of 3,464); the rest are stamped as a superset.
@Mixin(ClientPacketListener.class)
public abstract class GhostMobPacketsMixin {
   @Shadow private ClientLevel level;

   @Inject(method = "handleAddEntity", at = @At("RETURN"))
   private void ec$ghostAdd(ClientboundAddEntityPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.getId()); }

   @Inject(method = "handleMoveEntity", at = @At("RETURN"))
   private void ec$ghostMove(ClientboundMoveEntityPacket p, CallbackInfo ci) { if (this.level != null) GhostMobs.heard(p.getEntity(this.level)); }

   @Inject(method = "handleRotateMob", at = @At("RETURN"))
   private void ec$ghostHead(ClientboundRotateHeadPacket p, CallbackInfo ci) { if (this.level != null) GhostMobs.heard(p.getEntity(this.level)); }

   @Inject(method = "handleEntityEvent", at = @At("RETURN"))
   private void ec$ghostEvent(ClientboundEntityEventPacket p, CallbackInfo ci) { if (this.level != null) GhostMobs.heard(p.getEntity(this.level)); }

   @Inject(method = "handleSetEntityData", at = @At("RETURN"))
   private void ec$ghostData(ClientboundSetEntityDataPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.id()); }

   @Inject(method = "handleEntityPositionSync", at = @At("RETURN"))
   private void ec$ghostSync(ClientboundEntityPositionSyncPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.id()); }

   @Inject(method = "handleTeleportEntity", at = @At("RETURN"))
   private void ec$ghostTeleport(ClientboundTeleportEntityPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.id()); }

   @Inject(method = "handleSetEntityMotion", at = @At("RETURN"))
   private void ec$ghostMotion(ClientboundSetEntityMotionPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.id()); }

   @Inject(method = "handleSetEquipment", at = @At("RETURN"))
   private void ec$ghostEquipment(ClientboundSetEquipmentPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.getEntity()); }

   @Inject(method = "handleUpdateAttributes", at = @At("RETURN"))
   private void ec$ghostAttributes(ClientboundUpdateAttributesPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.getEntityId()); }

   @Inject(method = "handleHurtAnimation", at = @At("RETURN"))
   private void ec$ghostHurt(ClientboundHurtAnimationPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.id()); }

   @Inject(method = "handleDamageEvent", at = @At("RETURN"))
   private void ec$ghostDamage(ClientboundDamageEventPacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.entityId()); }

   @Inject(method = "handleAnimate", at = @At("RETURN"))
   private void ec$ghostAnimate(ClientboundAnimatePacket p, CallbackInfo ci) { GhostMobs.heard(this.level, p.getId()); }
}
