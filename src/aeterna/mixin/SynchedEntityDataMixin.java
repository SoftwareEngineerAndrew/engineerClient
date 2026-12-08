package io.github.aeterna.mixin;
import io.github.aeterna.*; import io.github.aeterna.residency.EntityResident; import net.minecraft.client.Minecraft; import net.minecraft.network.syncher.*; import net.minecraft.network.syncher.SynchedEntityData.*; import net.minecraft.world.entity.Entity; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SynchedEntityData.class)
abstract class SynchedEntityDataMixin {
   @Shadow @Final private SyncedDataHolder entity;
   @Shadow public abstract <T> T get(EntityDataAccessor<T> accessor);

   @Unique private void aeterna$onDataChange(EntityDataAccessor<?> acc, Object next, boolean changed) {
      if (!(this.entity instanceof CacheHolder h) || !Minecraft.getInstance().isSameThread()) return;
      if (acc == EntityAccessor.aeterna$dataSharedFlags()) { if (next instanceof Byte b) { h.aeterna$setSharedFlags(b); h.aeterna$clearEcHide(); } }
      else if (acc == EntityAccessor.aeterna$dataCustomNameVisible()) { if (next instanceof Boolean b) { h.aeterna$setCustomNameVisible(b); h.aeterna$clearEcHide(); } }
      else if (acc == EntityAccessor.aeterna$dataCustomName()) { h.aeterna$setHasCustomName(next instanceof java.util.Optional<?> o && o.isPresent()); h.aeterna$clearUpsideDown(); h.aeterna$clearEcHide(); }
      EntityResident r = h.aeterna$resident();
      if (r == null || !(this.entity instanceof Entity e) || !e.level().isClientSide() || !changed) return;
      if (acc == EntityAccessor.aeterna$dataCustomName() || acc == EntityAccessor.aeterna$dataCustomNameVisible()) r.onNameDataChanged();
      else if (acc != EntityAccessor.aeterna$dataAirSupply() && acc != EntityAccessor.aeterna$dataSilent() && acc != EntityAccessor.aeterna$dataNoGravity()) {
         Diagnostics.noteInvalidation("synchedData"); h.aeterna$setEntry(null);
      }
   }

   @Inject(method = "assignValue", at = @At("HEAD")) private void aeterna$assign(DataItem<?> item, DataValue<?> val, CallbackInfo ci) {
      Object next = val.value(); this.aeterna$onDataChange(item.getAccessor(), next, !RenderStateCache.sameValue(item.getValue(), next));
   }
   @Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", at = @At("HEAD")) private <T> void aeterna$set(EntityDataAccessor<T> acc, T val, boolean force, CallbackInfo ci) {
      this.aeterna$onDataChange(acc, val, force || !RenderStateCache.sameValue(this.get(acc), val));
   }
}
