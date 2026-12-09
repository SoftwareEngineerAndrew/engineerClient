package io.github.aeterna.mixin;

import io.github.aeterna.CacheHolder;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.residency.EntityResident;
import net.minecraft.client.Minecraft;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SynchedEntityData.class)
abstract class SynchedEntityDataMixin {
   @Shadow
   @Final
   private SyncedDataHolder entity;

   @Shadow
   public abstract <T> T get(EntityDataAccessor<T> accessor);

   @Unique
   private static void aeterna$mirrorFlag(CacheHolder holder, EntityDataAccessor<?> accessor, Object value) {
      if (accessor == EntityAccessor.aeterna$dataSharedFlags()) {
         if (value instanceof Byte b) {
            holder.aeterna$setSharedFlags(b);
            holder.aeterna$clearEcHide();
         }
      } else if (accessor == EntityAccessor.aeterna$dataCustomNameVisible()) {
         if (value instanceof Boolean b) {
            holder.aeterna$setCustomNameVisible(b);
            holder.aeterna$clearEcHide();
         }
      } else if (accessor == EntityAccessor.aeterna$dataCustomName()) {
         holder.aeterna$setHasCustomName(value instanceof java.util.Optional<?> opt && opt.isPresent());
         holder.aeterna$clearUpsideDown();
         holder.aeterna$clearEcHide();
      }
   }

   // A changed synced value invalidates the entity's cached render state. Every cached entry lives on an EntityResident
   // (aeterna$setEntry creates one), so resident == null means nothing is cached. Name data only marks the name dirty
   // (geometry kept). Live entries are re-extracted every frame anyway: invalidating them would just discard the
   // reusable state object and force a fresh allocation next frame.
   @Unique
   private void aeterna$onDataChanged(CacheHolder holder, EntityDataAccessor<?> accessor) {
      EntityResident resident = holder.aeterna$resident();
      if (resident == null) {
         return;
      }
      RenderStateCache.Entry cached = holder.aeterna$entry();
      if (cached != null) {
         // Project J: live entries key their gated name tag / light / canCache memo on this version
         RenderStateCache.onDataChanged(cached);
      }
      if (accessor == EntityAccessor.aeterna$dataCustomName() || accessor == EntityAccessor.aeterna$dataCustomNameVisible()) {
         resident.onNameDataChanged();
         return;
      }
      if (accessor == EntityAccessor.aeterna$dataAirSupply()
         || accessor == EntityAccessor.aeterna$dataSilent()
         || accessor == EntityAccessor.aeterna$dataNoGravity()) {
         return;
      }
      RenderStateCache.Entry entry = holder.aeterna$entry();
      if (entry != null && RenderStateCache.isLive(entry)) {
         return;
      }
      io.github.aeterna.Diagnostics.noteInvalidation("synchedData");
      holder.aeterna$setEntry(null);
   }

   @Unique
   private boolean aeterna$tracked(CacheHolder holder) {
      return holder.aeterna$resident() != null;
   }

   @Inject(method = "assignValue", at = @At("HEAD"))
   private void aeterna$assign(DataItem<?> item, DataValue<?> value, CallbackInfo ci) {
      if (this.entity instanceof CacheHolder holder && Minecraft.getInstance().isSameThread()) {
         EntityDataAccessor<?> accessor = item.getAccessor();
         Object next = value.value();
         aeterna$mirrorFlag(holder, accessor, next);
         if (aeterna$tracked(holder)
            && this.entity instanceof Entity e
            && e.level().isClientSide()
            && !RenderStateCache.sameValue(item.getValue(), next)) {
            aeterna$onDataChanged(holder, accessor);
         }
      }
   }

   @Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", at = @At("HEAD"))
   private <T> void aeterna$set(EntityDataAccessor<T> accessor, T value, boolean forceDirty, CallbackInfo ci) {
      if (this.entity instanceof CacheHolder holder && Minecraft.getInstance().isSameThread()) {
         aeterna$mirrorFlag(holder, accessor, value);
         if (aeterna$tracked(holder)
            && this.entity instanceof Entity e
            && e.level().isClientSide()
            && (forceDirty || !RenderStateCache.sameValue(this.get(accessor), value))) {
            aeterna$onDataChanged(holder, accessor);
         }
      }
   }
}
