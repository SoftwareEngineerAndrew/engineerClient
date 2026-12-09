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

   // A changed synced value: every cached entry lives on an EntityResident (aeterna$setEntry creates one), so resident == null
   // means nothing is cached. Entries are re-extracted every frame, so a change only bumps the version their gated appearance
   // steps key on (never discards the reusable state object); name data also marks a hologram resident's name dirty.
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
      if (this.entity instanceof net.minecraft.world.entity.decoration.ArmorStand) {
         // flags (crouch = discrete tag), small / marker (tag attachment): re-read with the name tag
         resident.dirtyName = true;
      }
      if (cached != null
         || accessor == EntityAccessor.aeterna$dataAirSupply()
         || accessor == EntityAccessor.aeterna$dataSilent()
         || accessor == EntityAccessor.aeterna$dataNoGravity()
         // health draws nothing (hurt flash and death come from entity events, not this value)
         || accessor == LivingEntityDataAccessor.aeterna$dataHealth()) {
         return;
      }
      // a resident without a live entry (hologram / retained): its cached geometry and name metadata are rebuilt
      io.github.aeterna.Diagnostics.noteInvalidation("synchedData");
      holder.aeterna$setEntry(null);
   }

   @Unique
   private boolean aeterna$tracked(CacheHolder holder) {
      return holder.aeterna$resident() != null;
   }

   // inside handleSetEntityData / Minecraft.tick: a failure drops the entity's cached state instead of throwing
   @Inject(method = "assignValue", at = @At("HEAD"))
   private void aeterna$assign(DataItem<?> item, DataValue<?> value, CallbackInfo ci) {
      try {
         this.aeterna$assignChecked(item, value);
      } catch (Throwable t) {
         this.aeterna$failed(t);
      }
   }

   @Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", at = @At("HEAD"))
   private <T> void aeterna$set(EntityDataAccessor<T> accessor, T value, boolean forceDirty, CallbackInfo ci) {
      try {
         this.aeterna$setChecked(accessor, value, forceDirty);
      } catch (Throwable t) {
         this.aeterna$failed(t);
      }
   }

   @Unique
   private void aeterna$failed(Throwable t) {
      io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.SYNCHED_DATA, t);
      try {
         if (this.entity instanceof CacheHolder holder) {
            holder.aeterna$setEntry(null);
         }
      } catch (Throwable t2) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.FALLBACK_INVALIDATE, t2);
      }
   }

   @Unique
   private void aeterna$assignChecked(DataItem<?> item, DataValue<?> value) {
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

   @Unique
   private <T> void aeterna$setChecked(EntityDataAccessor<T> accessor, T value, boolean forceDirty) {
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
