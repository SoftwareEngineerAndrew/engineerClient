package io.github.aeterna.mixin;
import io.github.aeterna.*; import io.github.aeterna.culling.SpatialVisibilityCache; import io.github.aeterna.residency.EntityResident; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.Entity.RemovalReason; import net.minecraft.world.entity.decoration.ArmorStand; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(Entity.class)
abstract class EntityMixin implements CacheHolder {
   @Unique private @Nullable EntityResident aeterna$resident;
   @Unique private byte aeterna$sharedFlags;
   @Unique private boolean aeterna$customNameVisible, aeterna$hasCustomName, aeterna$starredKnown, aeterna$starred, aeterna$upsideDownKnown, aeterna$upsideDown, aeterna$ecHidden, aeterna$losVisible = true;
   @Unique private long aeterna$losTick = -1L, aeterna$nametagLosTick = -1L, aeterna$animUpdateNs, aeterna$ecHideTick = -1L;
   @Unique private int aeterna$losGeoEpoch, aeterna$nametagLosState, aeterna$ecHideConfigHash;
   @Unique private double aeterna$losEntX, aeterna$losEntY, aeterna$losEntZ, aeterna$losCamX, aeterna$losCamY, aeterna$losCamZ;

   @Override public RenderStateCache.@Nullable Entry aeterna$entry() { return this.aeterna$resident != null ? this.aeterna$resident.legacyEntry : null; }
   @Override public void aeterna$setEntry(RenderStateCache.@Nullable Entry e) {
      EntityResident r = this.aeterna$resident;
      if (e == null) { if (r != null) { r.invalidateGeometry(); r.legacyEntry = null; r.dirtyName = true; } return; }
      if (r == null) { r = new EntityResident((Entity)(Object)this); this.aeterna$resident = r; }
      r.legacyEntry = e;
   }
   @Override public void aeterna$clearEntryOnly() { if (this.aeterna$resident != null) this.aeterna$resident.legacyEntry = null; }
   @Override public @Nullable EntityResident aeterna$resident() { return this.aeterna$resident; }
   @Override public void aeterna$setResident(@Nullable EntityResident r) { this.aeterna$resident = r; }
   @Override public byte aeterna$sharedFlags() { return this.aeterna$sharedFlags; }
   @Override public void aeterna$setSharedFlags(byte f) { this.aeterna$sharedFlags = f; }
   @Override public boolean aeterna$customNameVisible() { return this.aeterna$customNameVisible; }
   @Override public void aeterna$setCustomNameVisible(boolean v) { this.aeterna$customNameVisible = v; }
   @Override public boolean aeterna$hasCustomName() { return this.aeterna$hasCustomName; }
   @Override public void aeterna$setHasCustomName(boolean h) { this.aeterna$hasCustomName = h; }
   @Override public boolean aeterna$starredKnown() { return this.aeterna$starredKnown; }
   @Override public boolean aeterna$starred() { return this.aeterna$starred; }
   @Override public void aeterna$setStarred(boolean s) { this.aeterna$starredKnown = true; this.aeterna$starred = s; }
   @Override public long aeterna$losTick() { return this.aeterna$losTick; }
   @Override public int aeterna$losGeoEpoch() { return this.aeterna$losGeoEpoch; }
   @Override public boolean aeterna$losVisible() { return this.aeterna$losVisible; }
   @Override public boolean aeterna$losFastSameTick(long t, int g) { return this.aeterna$losTick == t && this.aeterna$losGeoEpoch == g; }
   @Override public boolean aeterna$losStillValid(long t, int g, double ex, double ey, double ez, double cx, double cy, double cz) {
      return SpatialVisibilityCache.isBodyLosStillValid(this.aeterna$losTick, t, this.aeterna$losGeoEpoch, g, this.aeterna$losEntX, this.aeterna$losEntY, this.aeterna$losEntZ, this.aeterna$losCamX, this.aeterna$losCamY, this.aeterna$losCamZ, ex, ey, ez, cx, cy, cz, ((Entity)(Object)this).getId(), this.aeterna$losVisible);
   }
   @Override public void aeterna$setLos(long t, int g, boolean v, double ex, double ey, double ez, double cx, double cy, double cz) {
      this.aeterna$losTick = t; this.aeterna$losGeoEpoch = g; this.aeterna$losVisible = v; this.aeterna$losEntX = ex; this.aeterna$losEntY = ey; this.aeterna$losEntZ = ez; this.aeterna$losCamX = cx; this.aeterna$losCamY = cy; this.aeterna$losCamZ = cz;
   }
   @Override public long aeterna$nametagLosTick() { return this.aeterna$nametagLosTick; }
   @Override public int aeterna$nametagLosState() { return this.aeterna$nametagLosState; }
   @Override public void aeterna$setNametagLos(long t, int s) { this.aeterna$nametagLosTick = t; this.aeterna$nametagLosState = s; }
   @Override public long aeterna$animUpdateNs() { return this.aeterna$animUpdateNs; }
   @Override public void aeterna$setAnimUpdateNs(long ns) { this.aeterna$animUpdateNs = ns; }
   @Override public boolean aeterna$upsideDownKnown() { return this.aeterna$upsideDownKnown; }
   @Override public boolean aeterna$upsideDown() { return this.aeterna$upsideDown; }
   @Override public void aeterna$setUpsideDown(boolean u) { this.aeterna$upsideDownKnown = true; this.aeterna$upsideDown = u; }
   @Override public void aeterna$clearUpsideDown() { this.aeterna$upsideDownKnown = false; }
   @Override public long aeterna$ecHideTick() { return this.aeterna$ecHideTick; }
   @Override public int aeterna$ecHideConfigHash() { return this.aeterna$ecHideConfigHash; }
   @Override public boolean aeterna$ecHidden() { return this.aeterna$ecHidden; }
   @Override public void aeterna$setEcHide(long t, int h, boolean hid) { this.aeterna$ecHideTick = t; this.aeterna$ecHideConfigHash = h; this.aeterna$ecHidden = hid; }
   @Override public void aeterna$clearEcHide() { this.aeterna$ecHideTick = -1L; }
   @Inject(method = "updateFluidInteraction", at = @At("HEAD"), cancellable = true) private void aeterna$skipArmorStandFluidTick(CallbackInfoReturnable<Boolean> cir) {
      if (Aeterna.enabled && (Object)this instanceof ArmorStand s && s.level().isClientSide() && (s.isMarker() || (s.isInvisible() && !s.isVehicle()))) cir.setReturnValue(false);
   }
   @Inject(method = "setRemoved", at = @At("HEAD")) private void aeterna$onRemoved(RemovalReason reason, CallbackInfo ci) {
      if (this.aeterna$resident != null && ((Entity)(Object)this).level().isClientSide()) { Diagnostics.noteInvalidation("entityRemoved"); this.aeterna$resident.invalidateAll(); this.aeterna$resident = null; }
   }
}
