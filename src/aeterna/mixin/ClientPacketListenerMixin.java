package io.github.aeterna.mixin;

import com.mojang.datafixers.util.Pair;
import io.github.aeterna.Aeterna;
import io.github.aeterna.CacheHolder;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.residency.EntityResident;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
   @Shadow
   private ClientLevel level;

   @Inject(method = "handleSetEquipment", at = @At("HEAD"))
   private void aeterna$equipment(ClientboundSetEquipmentPacket packet, CallbackInfo ci) {
      if (this.level != null
         && Minecraft.getInstance().isSameThread()
         && this.level.getEntity(packet.getEntity()) instanceof LivingEntity living
         && living instanceof CacheHolder holder) {
         EntityResident resident = holder.aeterna$resident();
         if (holder.aeterna$entry() != null || resident != null) {
            List<Pair<EquipmentSlot, ItemStack>> slots = packet.getSlots();
            for (int i = 0, n = slots.size(); i < n; i++) {
               Pair<EquipmentSlot, ItemStack> slot = slots.get(i);
               if (!ItemStack.matches(living.getItemBySlot(slot.getFirst()), slot.getSecond())) {
                  if (resident != null) {
                     resident.invalidateAll();
                  } else {
                     holder.aeterna$setEntry(null);
                  }
                  return;
               }
            }
         }
      }
   }

   @Inject(method = "handleLogin", at = @At("HEAD"))
   private void aeterna$onLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
      if (Minecraft.getInstance().isSameThread()) {
         Aeterna.clearAllCaches();
      }
   }

   @Inject(method = "handleRespawn", at = @At("HEAD"))
   private void aeterna$onRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
      if (Minecraft.getInstance().isSameThread()) {
         Aeterna.clearAllCaches();
      }
   }

   @Inject(method = "handleEntityEvent", at = @At("RETURN"))
   private void aeterna$event(ClientboundEntityEventPacket packet, CallbackInfo ci) {
      if (this.level != null && Minecraft.getInstance().isSameThread()) {
         RenderStateCache.invalidate(packet.getEntity(this.level));
      }
   }
}
