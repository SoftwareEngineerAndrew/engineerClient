package io.github.aeterna.mixin;
import com.mojang.datafixers.util.Pair; import io.github.aeterna.*; import io.github.aeterna.residency.EntityResident; import java.util.List; import net.minecraft.client.Minecraft; import net.minecraft.client.multiplayer.*; import net.minecraft.network.protocol.game.*; import net.minecraft.world.entity.*; import net.minecraft.world.item.ItemStack; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
   @Shadow private ClientLevel level;

   @Inject(method = "handleSetEquipment", at = @At("HEAD"))
   private void aeterna$equipment(ClientboundSetEquipmentPacket pkt, CallbackInfo ci) {
      if (this.level == null || !Minecraft.getInstance().isSameThread()) return;
      if (!(this.level.getEntity(pkt.getEntity()) instanceof LivingEntity liv) || !(liv instanceof CacheHolder h)) return;
      EntityResident r = h.aeterna$resident();
      if (h.aeterna$entry() == null && r == null) return;
      List<Pair<EquipmentSlot, ItemStack>> slots = pkt.getSlots();
      for (int i = 0, n = slots.size(); i < n; i++) {
         Pair<EquipmentSlot, ItemStack> s = slots.get(i);
         if (!ItemStack.matches(liv.getItemBySlot(s.getFirst()), s.getSecond())) {
            if (r != null) r.invalidateAll(); else h.aeterna$setEntry(null);
            return;
         }
      }
   }

   @Inject(method = "handleLogin", at = @At("HEAD")) private void aeterna$onLogin(ClientboundLoginPacket p, CallbackInfo ci) { if (Minecraft.getInstance().isSameThread()) Aeterna.onWorldSwap(); }
   @Inject(method = "handleRespawn", at = @At("HEAD")) private void aeterna$onRespawn(ClientboundRespawnPacket p, CallbackInfo ci) { if (Minecraft.getInstance().isSameThread()) Aeterna.onWorldSwap(); }
   @Inject(method = "handleEntityEvent", at = @At("RETURN")) private void aeterna$event(ClientboundEntityEventPacket p, CallbackInfo ci) { if (this.level != null && Minecraft.getInstance().isSameThread()) RenderStateCache.invalidate(p.getEntity(this.level)); }
}
