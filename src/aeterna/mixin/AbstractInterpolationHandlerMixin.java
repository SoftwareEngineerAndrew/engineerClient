package io.github.aeterna.mixin;

import io.github.aeterna.MobInterpolation;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AbstractInterpolationHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LinearInterpolationHandler;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.SteppedInterpolationHandler;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Mob Smoothness Server Rate, render-only (MobInterpolation doc): the real handler is never changed; a shadow handler of the same
// vanilla class on a level-less Marker gets the tuned steps and the same interpolateTo / applyPredictedMovement / interpolate calls,
// and only the drawn position reads it. Also measures packet-target arrival of the drawn position (all modes).
@Mixin(AbstractInterpolationHandler.class)
abstract class AbstractInterpolationHandlerMixin implements MobInterpolation.Handler {
   @Shadow
   @Final
   protected Entity entity;

   @Shadow
   protected int interpolationSteps;

   @Shadow
   protected void interpolateTo(PositionPath path, float yRot, float xRot) {
      throw new AssertionError("shadow");
   }

   @Shadow
   protected abstract PositionAndRotation.Mutable interpolationData();

   // the target the step about to run lerps to (prediction deltas already applied by adjustInterpolationTargetFromDeltas)
   @Inject(method = "interpolate()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/AbstractInterpolationHandler;doInterpolate()V"))
   private void aeterna$noteStep(CallbackInfo ci) {
      this.aeterna$lastStep = this.interpolationData().position();
      this.aeterna$stepped = true;
   }

   @Override
   public @Nullable Vec3 aeterna$activeTarget() {
      return this.aeterna$self().hasActiveInterpolation() ? this.interpolationData().position() : null;
   }

   @Override
   public @Nullable Vec3 aeterna$lastStepTarget() {
      return this.aeterna$lastStep;
   }

   @Override
   public void aeterna$setLastStepTarget(@Nullable Vec3 target) {
      this.aeterna$lastStep = target;
   }

   @Override
   public boolean aeterna$takeStepped() {
      boolean s = this.aeterna$stepped;
      this.aeterna$stepped = false;
      return s;
   }

   // hasActiveInterpolation / cancel / target are InterpolationHandler's (implemented by the subclasses): through the interface
   @Unique
   private InterpolationHandler aeterna$self() {
      return (InterpolationHandler) (Object) this;
   }

   @Unique private int aeterna$vanillaSteps;
   @Unique private boolean aeterna$isShadow;

   @Unique private @Nullable Marker aeterna$shadowEntity;
   @Unique private @Nullable InterpolationHandler aeterna$shadow;
   @Unique private int aeterna$shadowEpoch = -1;
   // the real entity's position and old position at the end of its last tick: the shadow is drawn only while both still hold
   @Unique private boolean aeterna$recorded;
   // exact target bookkeeping for the shadow consistency rule (MobInterpolation.shouldResyncShadow)
   @Unique private @Nullable Vec3 aeterna$lastStep;
   @Unique private boolean aeterna$stepped;
   @Unique private boolean aeterna$selfWasActive;
   @Unique private double aeterna$realX, aeterna$realY, aeterna$realZ, aeterna$realOX, aeterna$realOY, aeterna$realOZ;

   // packet target arrival of the drawn position (every mode)
   @Unique private boolean aeterna$targetKnown;
   @Unique private double aeterna$targetX, aeterna$targetY, aeterna$targetZ;
   @Unique private long aeterna$targetSetNs;
   @Unique private boolean aeterna$targetMeasured;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$created(Entity entity, int interpolationSteps, CallbackInfo ci) {
      this.aeterna$vanillaSteps = interpolationSteps;
      MobInterpolation.handlersCreated++;
   }

   @Inject(method = "interpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V", at = @At("HEAD"))
   private void aeterna$trackTarget(PositionPath path, float yRot, float xRot, CallbackInfo ci) {
      if (this.aeterna$isShadow || this.entity == null || !this.entity.level().isClientSide()) {
         return;
      }
      Vec3 end = path.endPosition();
      if (adm.ec.events.core.PostGuard.wants(adm.ec.events.EntityEvent.Move.class)) {
         adm.ec.events.core.EventBus.INSTANCE.postAndCatch(new adm.ec.events.EntityEvent.Move(this.entity, end));
      }
      if (!this.aeterna$targetKnown || end.x != this.aeterna$targetX || end.y != this.aeterna$targetY || end.z != this.aeterna$targetZ) {
         this.aeterna$targetSetNs = System.nanoTime();
         this.aeterna$targetMeasured = false;
      }
      this.aeterna$targetKnown = true;
      this.aeterna$targetX = end.x;
      this.aeterna$targetY = end.y;
      this.aeterna$targetZ = end.z;
   }

   // the real handler has started this path (its start = the entity's current state): the shadow gets the same call
   @Inject(method = "interpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V", at = @At("RETURN"))
   private void aeterna$feedShadow(PositionPath path, float yRot, float xRot, CallbackInfo ci) {
      if (this.aeterna$isShadow || this.entity == null || !this.entity.level().isClientSide()) {
         return;
      }
      int tuned = MobInterpolation.drawnSteps(this.entity, this.aeterna$vanillaSteps);
      if (tuned >= this.aeterna$vanillaSteps) {
         this.aeterna$shadowEpoch = -1;
         this.aeterna$recorded = false;
         return;
      }
      if (!this.aeterna$ensureShadow(tuned)) {
         return;
      }
      ((MobInterpolation.Handler) this.aeterna$shadow).aeterna$shadowFeed(path, yRot, xRot);
      MobInterpolation.shadowFeeds++;
   }

   @Inject(method = "applyPredictedMovement", at = @At("RETURN"))
   private void aeterna$predictShadow(Vec3 delta, CallbackInfo ci) {
      if (!this.aeterna$isShadow && this.aeterna$shadowCurrent()) {
         this.aeterna$shadow.applyPredictedMovement(delta);
      }
   }

   // vanilla calls interpolate() every tick (idle: cancel; else prediction deltas, step, last position): the shadow ticks the
   // same way, then the exact consistency rules resync it, then the real entity's position is recorded for the drawn check
   @Inject(method = "interpolate()V", at = @At("RETURN"))
   private void aeterna$tickShadow(CallbackInfo ci) {
      if (this.aeterna$isShadow) {
         return;
      }
      if (!this.aeterna$shadowCurrent() || !MobInterpolation.active()) {
         this.aeterna$recorded = false;
         this.aeterna$stepped = false;
         this.aeterna$selfWasActive = false;
         return;
      }
      Marker shadowEntity = this.aeterna$shadowEntity;
      InterpolationHandler shadow = this.aeterna$shadow;
      MobInterpolation.Handler sh = (MobInterpolation.Handler) shadow;
      boolean selfStepped = this.aeterna$takeStepped();
      shadowEntity.setOldPosAndRot();
      shadow.interpolate();
      sh.aeterna$takeStepped();
      double rx = this.entity.getX();
      double ry = this.entity.getY();
      double rz = this.entity.getZ();
      Vec3 selfActive = this.aeterna$activeTarget();
      // idle now without its own step: either cancelled since last tick (was active) or moved while idle (teleport / snap)
      boolean realMovedOther = selfActive == null && !selfStepped
         && (this.aeterna$selfWasActive || !this.aeterna$recorded || rx != this.aeterna$realX || ry != this.aeterna$realY || rz != this.aeterna$realZ);
      if (MobInterpolation.shouldResyncShadow(selfActive, sh.aeterna$activeTarget(), this.aeterna$lastStep, sh.aeterna$lastStepTarget(), realMovedOther)) {
         this.aeterna$resync();
      }
      this.aeterna$selfWasActive = selfActive != null;
      this.aeterna$realX = rx;
      this.aeterna$realY = ry;
      this.aeterna$realZ = rz;
      this.aeterna$realOX = this.entity.xOld;
      this.aeterna$realOY = this.entity.yOld;
      this.aeterna$realOZ = this.entity.zOld;
      this.aeterna$recorded = true;
   }

   @Unique
   private boolean aeterna$shadowCurrent() {
      return this.aeterna$shadow != null && this.aeterna$shadowEpoch == MobInterpolation.epoch;
   }

   // a shadow of the real handler's own class on a Marker that is never added to the level (no ticking, no events, nothing sent)
   @Unique
   private boolean aeterna$ensureShadow(int tuned) {
      if (this.aeterna$shadowCurrent() && this.aeterna$shadowEntity.level() == this.entity.level()) {
         return true;
      }
      if (this.aeterna$shadow == null || this.aeterna$shadowEntity.level() != this.entity.level()) {
         Object self = this;
         Marker marker = new Marker(EntityTypes.MARKER, this.entity.level());
         InterpolationHandler h;
         if (self instanceof SteppedInterpolationHandler) {
            h = SteppedInterpolationHandler.create(marker);
         } else if (self instanceof LinearInterpolationHandler) {
            h = LinearInterpolationHandler.create(marker, tuned);
         } else {
            return false;
         }
         ((MobInterpolation.Handler) h).aeterna$markShadow();
         this.aeterna$shadowEntity = marker;
         this.aeterna$shadow = h;
         MobInterpolation.shadowsCreated++;
      }
      ((MobInterpolation.Handler) this.aeterna$shadow).aeterna$setShadowSteps(tuned);
      this.aeterna$resync();
      this.aeterna$shadowEpoch = MobInterpolation.epoch;
      return true;
   }

   // the shadow becomes the real entity's current state with nothing queued
   @Unique
   private void aeterna$resync() {
      Marker m = this.aeterna$shadowEntity;
      m.setPos(this.entity.getX(), this.entity.getY(), this.entity.getZ());
      m.xOld = this.entity.xOld;
      m.yOld = this.entity.yOld;
      m.zOld = this.entity.zOld;
      m.setYRot(this.entity.getYRot());
      m.setXRot(this.entity.getXRot());
      this.aeterna$shadow.cancel();
      ((MobInterpolation.Handler) this.aeterna$shadow).aeterna$setLastStepTarget(this.aeterna$lastStep);
      MobInterpolation.shadowResyncs++;
   }

   @Override
   public boolean aeterna$drawnAt(float pt) {
      if (this.aeterna$isShadow || !this.aeterna$recorded || !this.aeterna$shadowCurrent()) {
         return false;
      }
      Entity e = this.entity;
      if (e.getX() != this.aeterna$realX || e.getY() != this.aeterna$realY || e.getZ() != this.aeterna$realZ
         || e.xOld != this.aeterna$realOX || e.yOld != this.aeterna$realOY || e.zOld != this.aeterna$realOZ) {
         MobInterpolation.drawnFallbacks++;
         return false;
      }
      Marker m = this.aeterna$shadowEntity;
      MobInterpolation.sampleX = Mth.lerp(pt, m.xOld, m.getX());
      MobInterpolation.sampleY = Mth.lerp(pt, m.yOld, m.getY());
      MobInterpolation.sampleZ = Mth.lerp(pt, m.zOld, m.getZ());
      return true;
   }

   @Override
   public void aeterna$shadowFeed(PositionPath path, float yRot, float xRot) {
      this.interpolateTo(path, yRot, xRot);
   }

   @Override
   public void aeterna$markShadow() {
      this.aeterna$isShadow = true;
   }

   @Override
   public void aeterna$setShadowSteps(int steps) {
      if (this.aeterna$isShadow) {
         this.interpolationSteps = steps;
      }
   }

   @Override
   public void aeterna$checkArrival(double x, double y, double z, long nowNs, double epsSq) {
      if (!this.aeterna$targetKnown || this.aeterna$targetMeasured || this.aeterna$targetSetNs == 0L) {
         return;
      }
      if (MobInterpolation.withinEpsilon(x, y, z, this.aeterna$targetX, this.aeterna$targetY, this.aeterna$targetZ, epsSq)) {
         this.aeterna$targetMeasured = true;
         MobInterpolation.recordTargetArrival(nowNs - this.aeterna$targetSetNs);
      }
   }
}
