package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.CacheHolder;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.residency.EntityResident;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
abstract class EntityMixin implements CacheHolder {
   @Unique
   private @Nullable EntityResident aeterna$resident;

   @Unique
   private byte aeterna$sharedFlags;

   @Unique
   private boolean aeterna$customNameVisible;

   @Unique
   private boolean aeterna$hasCustomName;

   @Unique
   private boolean aeterna$starredKnown;

   @Unique
   private boolean aeterna$starred;

   @Unique
   private boolean aeterna$upsideDownKnown;

   @Unique
   private boolean aeterna$upsideDown;

   @Unique
   private long aeterna$losTick = -1L;

   @Unique
   private int aeterna$losGeoEpoch;

   @Unique
   private boolean aeterna$losVisible = true;

   @Unique
   private double aeterna$losEntX;

   @Unique
   private double aeterna$losEntY;

   @Unique
   private double aeterna$losEntZ;

   @Unique
   private double aeterna$losCamX;

   @Unique
   private double aeterna$losCamY;

   @Unique
   private double aeterna$losCamZ;

   @Unique
   private long aeterna$nametagLosTick = -1L;

   @Unique
   private int aeterna$nametagLosState;

   @Unique
   private long aeterna$ecHideTick = -1L;

   @Unique
   private int aeterna$ecHideConfigHash;

   @Unique
   private boolean aeterna$ecHidden;

   @Override
   public RenderStateCache.@Nullable Entry aeterna$entry() {
      EntityResident resident = this.aeterna$resident;
      return resident != null ? resident.legacyEntry : null;
   }

   @Override
   public void aeterna$setEntry(RenderStateCache.@Nullable Entry entry) {
      EntityResident resident = this.aeterna$resident;
      if (entry == null) {
         if (resident != null) {
            resident.invalidateGeometry();
            resident.legacyEntry = null;
            resident.dirtyName = true;
         }
         return;
      }
      if (resident == null) {
         resident = new EntityResident((Entity)(Object)this);
         this.aeterna$resident = resident;
      }
      resident.legacyEntry = entry;
   }

   @Override
   public void aeterna$clearEntryOnly() {
      EntityResident resident = this.aeterna$resident;
      if (resident != null) {
         resident.legacyEntry = null;
      }
   }

   @Unique
   private io.github.aeterna.culling.@Nullable EntityVisState aeterna$visState;

   @Override
   public io.github.aeterna.culling.@Nullable EntityVisState aeterna$visState() {
      return this.aeterna$visState;
   }

   @Override
   public void aeterna$setVisState(io.github.aeterna.culling.EntityVisState state) {
      this.aeterna$visState = state;
   }

   @Override
   public @Nullable EntityResident aeterna$resident() {
      return this.aeterna$resident;
   }

   @Override
   public void aeterna$setResident(@Nullable EntityResident resident) {
      this.aeterna$resident = resident;
   }

   @Override
   public byte aeterna$sharedFlags() {
      return this.aeterna$sharedFlags;
   }

   @Override
   public void aeterna$setSharedFlags(byte flags) {
      this.aeterna$sharedFlags = flags;
   }

   @Override
   public boolean aeterna$customNameVisible() {
      return this.aeterna$customNameVisible;
   }

   @Override
   public void aeterna$setCustomNameVisible(boolean visible) {
      this.aeterna$customNameVisible = visible;
   }

   @Override
   public boolean aeterna$hasCustomName() {
      return this.aeterna$hasCustomName;
   }

   @Override
   public void aeterna$setHasCustomName(boolean has) {
      this.aeterna$hasCustomName = has;
   }

   @Override
   public boolean aeterna$starredKnown() {
      return this.aeterna$starredKnown;
   }

   @Override
   public boolean aeterna$starred() {
      return this.aeterna$starred;
   }

   @Override
   public void aeterna$setStarred(boolean starred) {
      this.aeterna$starredKnown = true;
      this.aeterna$starred = starred;
   }

   @Override
   public long aeterna$losTick() {
      return this.aeterna$losTick;
   }

   @Override
   public int aeterna$losGeoEpoch() {
      return this.aeterna$losGeoEpoch;
   }

   @Override
   public boolean aeterna$losVisible() {
      return this.aeterna$losVisible;
   }

   @Override
   public boolean aeterna$losFastSameTick(long tick, int geoEpoch) {
      return this.aeterna$losTick == tick && this.aeterna$losGeoEpoch == geoEpoch;
   }

   @Override
   public boolean aeterna$losStillValid(long tick, int geoEpoch, double ex, double ey, double ez, double cx, double cy, double cz) {
      return SpatialVisibilityCache.isBodyLosStillValid(
         this.aeterna$losTick,
         tick,
         this.aeterna$losGeoEpoch,
         geoEpoch,
         this.aeterna$losEntX,
         this.aeterna$losEntY,
         this.aeterna$losEntZ,
         this.aeterna$losCamX,
         this.aeterna$losCamY,
         this.aeterna$losCamZ,
         ex,
         ey,
         ez,
         cx,
         cy,
         cz,
         ((Entity)(Object)this).getId(),
         this.aeterna$losVisible
      );
   }

   @Override
   public void aeterna$setLos(long tick, int geoEpoch, boolean visible, double ex, double ey, double ez, double cx, double cy, double cz) {
      this.aeterna$losTick = tick;
      this.aeterna$losGeoEpoch = geoEpoch;
      this.aeterna$losVisible = visible;
      this.aeterna$losEntX = ex;
      this.aeterna$losEntY = ey;
      this.aeterna$losEntZ = ez;
      this.aeterna$losCamX = cx;
      this.aeterna$losCamY = cy;
      this.aeterna$losCamZ = cz;
   }

   @Override
   public long aeterna$nametagLosTick() {
      return this.aeterna$nametagLosTick;
   }

   @Override
   public int aeterna$nametagLosState() {
      return this.aeterna$nametagLosState;
   }

   @Override
   public void aeterna$setNametagLos(long tick, int state) {
      this.aeterna$nametagLosTick = tick;
      this.aeterna$nametagLosState = state;
   }

   @Override
   public boolean aeterna$upsideDownKnown() {
      return this.aeterna$upsideDownKnown;
   }

   @Override
   public boolean aeterna$upsideDown() {
      return this.aeterna$upsideDown;
   }

   @Override
   public void aeterna$setUpsideDown(boolean upsideDown) {
      this.aeterna$upsideDownKnown = true;
      this.aeterna$upsideDown = upsideDown;
   }

   @Override
   public void aeterna$clearUpsideDown() {
      this.aeterna$upsideDownKnown = false;
   }

   @Override
   public long aeterna$ecHideTick() {
      return this.aeterna$ecHideTick;
   }

   @Override
   public int aeterna$ecHideConfigHash() {
      return this.aeterna$ecHideConfigHash;
   }

   @Override
   public boolean aeterna$ecHidden() {
      return this.aeterna$ecHidden;
   }

   @Override
   public void aeterna$setEcHide(long tick, int configHash, boolean hidden) {
      this.aeterna$ecHideTick = tick;
      this.aeterna$ecHideConfigHash = configHash;
      this.aeterna$ecHidden = hidden;
   }

   @Override
   public void aeterna$clearEcHide() {
      this.aeterna$ecHideTick = -1L;
   }

   @Inject(method = "updateFluidInteraction", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipArmorStandFluidTick(CallbackInfoReturnable<Boolean> cir) {
      if (Aeterna.enabled
         && (Object)this instanceof ArmorStand stand
         && stand.level().isClientSide()
         && (stand.isMarker() || (stand.isInvisible() && !stand.isVehicle()))) {
         cir.setReturnValue(false);
      }
   }

   @Inject(method = "setRemoved", at = @At("HEAD"))
   private void aeterna$onRemoved(RemovalReason reason, CallbackInfo ci) {
      EntityResident resident = this.aeterna$resident;
      if (resident != null && ((Entity)(Object)this).level().isClientSide()) {
         io.github.aeterna.Diagnostics.noteInvalidation("entityRemoved");
         resident.invalidateAll();
         this.aeterna$resident = null;
      }
   }
}
