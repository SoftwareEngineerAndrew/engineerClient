package io.github.aeterna.mixin;

import com.adm.utils.ServerUtils;
import io.github.aeterna.MobInterpolation;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AbstractInterpolationHandler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Mob Smoothness: every client handler keeps vanilla steps, per-entity packet-gap cadences, render-time glide state,
// and target-arrival latency tracking (zero allocation, primitive fields directly on the handler).
@Mixin(AbstractInterpolationHandler.class)
abstract class AbstractInterpolationHandlerMixin implements MobInterpolation.Handler {
   @Shadow
   @Final
   protected Entity entity;

   @Shadow
   protected int interpolationSteps;

   // private in AbstractInterpolationHandler (javap 26.3): a shadow must match the target's own declaration
   @Shadow
   private void setLastPositionAndRotation() {
      throw new AssertionError("shadow");
   }

   // hasActiveInterpolation() and cancel() are InterpolationHandler's: AbstractInterpolationHandler only inherits them abstract and
   // Stepped/LinearInterpolationHandler implement them, so a @Shadow here fails to apply (crashed every login on adf877aa).
   // Called through the interface the target implements: invokeinterface reaches the subclass's implementation.
   @Unique
   private InterpolationHandler aeterna$self() {
      return (InterpolationHandler) (Object) this;
   }

   @Unique
   private int aeterna$vanillaSteps;

   // Dynamic cadence learning from consecutive packet server ticks (clientServerTick)
   @Unique private int aeterna$lastPacketTick;
   @Unique private int aeterna$gap0;
   @Unique private int aeterna$gap1;
   @Unique private int aeterna$gapCount;

   // Packet target arrival latency tracking (measured across ALL modes: Smooth, Server Rate, Render Time)
   @Unique private boolean aeterna$targetKnown;
   @Unique private double aeterna$targetX;
   @Unique private double aeterna$targetY;
   @Unique private double aeterna$targetZ;
   @Unique private float aeterna$targetYRot;
   @Unique private float aeterna$targetXRot;
   @Unique private long aeterna$targetSetNs;
   @Unique private boolean aeterna$targetMeasured;

   // Render-Time continuous wall-clock interpolation
   @Unique private boolean aeterna$rtActive;
   @Unique private long aeterna$rtStartNs;
   @Unique private long aeterna$rtDurationNs;
   @Unique private double aeterna$rtStartX;
   @Unique private double aeterna$rtStartY;
   @Unique private double aeterna$rtStartZ;
   @Unique private float aeterna$rtStartYRot;
   @Unique private float aeterna$rtStartXRot;
   @Unique private double aeterna$rtAppliedX;
   @Unique private double aeterna$rtAppliedY;
   @Unique private double aeterna$rtAppliedZ;
   @Unique private boolean aeterna$rtHasApplied;
   // planned end of the last glide (0 = none / dropped): the next packet's lateness against it (MobInterpolation.recordGlideRestart)
   @Unique private long aeterna$rtEndNs;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$retarget(Entity entity, int interpolationSteps, CallbackInfo ci) {
      this.aeterna$vanillaSteps = interpolationSteps;
      this.interpolationSteps = MobInterpolation.onHandlerCreated(entity, interpolationSteps);
   }

   @Inject(method = "interpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V", at = @At("HEAD"))
   private void aeterna$onInterpolateTo(PositionPath path, float yRot, float xRot, CallbackInfo ci) {
      if (this.entity == null || !this.entity.level().isClientSide()) {
         return;
      }
      int srvTick = ServerUtils.getClientServerTick();
      if (srvTick > 0) {
         if (this.aeterna$lastPacketTick > 0) {
            int dt = srvTick - this.aeterna$lastPacketTick;
            if (dt >= 1 && dt <= this.aeterna$vanillaSteps) {
               this.aeterna$gap0 = this.aeterna$gap1;
               this.aeterna$gap1 = dt;
               this.aeterna$gapCount++;
            }
         }
         this.aeterna$lastPacketTick = srvTick;
      }

      long nowNs = System.nanoTime();
      Vec3 end = path.endPosition();
      boolean moved = !this.aeterna$targetKnown || !MobInterpolation.withinEpsilon(
         end.x, end.y, end.z, this.aeterna$targetX, this.aeterna$targetY, this.aeterna$targetZ, 1e-8);
      boolean rotChanged = !this.aeterna$targetKnown
         || Math.abs(Mth.wrapDegrees(yRot - this.aeterna$targetYRot)) > 1e-4F
         || Math.abs(xRot - this.aeterna$targetXRot) > 1e-4F;
      if (moved) {
         this.aeterna$targetSetNs = nowNs;
         this.aeterna$targetMeasured = false;
      }
      this.aeterna$targetKnown = true;
      this.aeterna$targetX = end.x;
      this.aeterna$targetY = end.y;
      this.aeterna$targetZ = end.z;
      this.aeterna$targetYRot = yRot;
      this.aeterna$targetXRot = xRot;

      if (this.interpolationSteps <= 0 || !MobInterpolation.renderTimeActive(this.entity, this.aeterna$vanillaSteps)) {
         this.aeterna$rtActive = false;
         this.aeterna$rtEndNs = 0L;
         this.aeterna$rtHasApplied = false;
         return;
      }
      if (this.aeterna$rtActive && !moved && !rotChanged) {
         return;
      }

      double extX = this.entity.getX();
      double extY = this.entity.getY();
      double extZ = this.entity.getZ();
      double curX = extX;
      double curY = extY;
      double curZ = extZ;
      float curYRot = this.entity.getYRot();
      float curXRot = this.entity.getXRot();
      if (this.aeterna$rtActive) {
         double uPrev = MobInterpolation.progress(nowNs, this.aeterna$rtStartNs, this.aeterna$rtDurationNs);
         // Note: check external snap against raw entity pos before replacing curX/Y/Z with the smooth sample.
         if (!this.aeterna$rtHasApplied || MobInterpolation.withinEpsilon(
            extX, extY, extZ, this.aeterna$rtAppliedX, this.aeterna$rtAppliedY, this.aeterna$rtAppliedZ, 0.25)) {
            curX = MobInterpolation.lerpCoord(this.aeterna$rtStartX, this.aeterna$targetX, uPrev);
            curY = MobInterpolation.lerpCoord(this.aeterna$rtStartY, this.aeterna$targetY, uPrev);
            curZ = MobInterpolation.lerpCoord(this.aeterna$rtStartZ, this.aeterna$targetZ, uPrev);
            curYRot = MobInterpolation.rotLerpDeg(this.aeterna$rtStartYRot, this.aeterna$targetYRot, uPrev);
            curXRot = MobInterpolation.rotLerpDeg(this.aeterna$rtStartXRot, this.aeterna$targetXRot, uPrev);
         }
      }

      this.aeterna$rtStartX = curX;
      this.aeterna$rtStartY = curY;
      this.aeterna$rtStartZ = curZ;
      this.aeterna$rtStartYRot = curYRot;
      this.aeterna$rtStartXRot = curXRot;
      int prior = MobInterpolation.renderTimePriorPos(this.entity, this.aeterna$vanillaSteps);
      int ticks = MobInterpolation.resolveCadenceTicks(this.aeterna$gapCount, this.aeterna$gap0, this.aeterna$gap1, prior, this.aeterna$vanillaSteps);
      if (this.aeterna$gapCount >= 2) {
         MobInterpolation.rtAdaptiveHits++;
      }
      long lateNs = Long.MIN_VALUE;
      if (moved && this.aeterna$rtEndNs != 0L) {
         lateNs = nowNs - this.aeterna$rtEndNs;
         MobInterpolation.recordGlideRestart(lateNs);
      }
      this.aeterna$rtStartNs = nowNs;
      this.aeterna$rtDurationNs = ticks * 50_000_000L;
      this.aeterna$rtEndNs = nowNs + this.aeterna$rtDurationNs;
      io.github.aeterna.MotionProbe.glide(this.entity, this.aeterna$targetX, this.aeterna$targetY, this.aeterna$targetZ, this.aeterna$rtDurationNs, lateNs);
      this.aeterna$rtActive = true;
      this.aeterna$rtAppliedX = curX;
      this.aeterna$rtAppliedY = curY;
      this.aeterna$rtAppliedZ = curZ;
      this.aeterna$rtHasApplied = true;
      MobInterpolation.rtRetargets++;
   }

   @Inject(method = "interpolate()V", at = @At("HEAD"), cancellable = true)
   private void aeterna$rtTickInterpolate(CallbackInfo ci) {
      if (!this.aeterna$rtActive) {
         return;
      }
      if (!this.aeterna$self().hasActiveInterpolation()) {
         this.aeterna$rtActive = false;
         this.aeterna$rtHasApplied = false;
         this.aeterna$rtEndNs = 0L;
         return;
      }
      if (!MobInterpolation.renderTimeActive(this.entity, this.aeterna$vanillaSteps)) {
         this.aeterna$rtActive = false;
         this.aeterna$rtHasApplied = false;
         this.aeterna$rtEndNs = 0L;
         this.aeterna$self().cancel();
         return;
      }
      // If entity snapped externally (e.g. teleport/dismount), drop render-time glide cleanly.
      if (this.aeterna$rtHasApplied && !MobInterpolation.withinEpsilon(
         this.entity.getX(), this.entity.getY(), this.entity.getZ(),
         this.aeterna$rtAppliedX, this.aeterna$rtAppliedY, this.aeterna$rtAppliedZ, 0.25)) {
         this.aeterna$rtActive = false;
         this.aeterna$rtHasApplied = false;
         this.aeterna$rtEndNs = 0L;
         this.aeterna$self().cancel();
         return;
      }
      long nowNs = System.nanoTime();
      double u = MobInterpolation.progress(nowNs, this.aeterna$rtStartNs, this.aeterna$rtDurationNs);
      double gx = MobInterpolation.lerpCoord(this.aeterna$rtStartX, this.aeterna$targetX, u);
      double gy = MobInterpolation.lerpCoord(this.aeterna$rtStartY, this.aeterna$targetY, u);
      double gz = MobInterpolation.lerpCoord(this.aeterna$rtStartZ, this.aeterna$targetZ, u);
      float gYRot = MobInterpolation.rotLerpDeg(this.aeterna$rtStartYRot, this.aeterna$targetYRot, u);
      float gXRot = MobInterpolation.rotLerpDeg(this.aeterna$rtStartXRot, this.aeterna$targetXRot, u);

      this.entity.setPos(gx, gy, gz);
      this.entity.setYRot(gYRot);
      this.entity.setXRot(gXRot);
      this.setLastPositionAndRotation();
      this.aeterna$rtAppliedX = gx;
      this.aeterna$rtAppliedY = gy;
      this.aeterna$rtAppliedZ = gz;
      this.aeterna$rtHasApplied = true;
      if (u >= 1.0) {
         // Cancel vanilla's queued steps so SteppedInterpolationHandler never replays stale steps on subsequent ticks.
         this.aeterna$self().cancel();
         this.aeterna$rtActive = false;
      }
      ci.cancel();
   }

   @Override
   public int aeterna$vanillaSteps() {
      return this.aeterna$vanillaSteps;
   }

   @Override
   public int aeterna$steps() {
      return this.interpolationSteps;
   }

   @Override
   public void aeterna$setSteps(int steps) {
      this.interpolationSteps = steps;
   }

   // Render Time's per-frame position: the glide sampled at nowNs, written to MobInterpolation.sampleX/Y/Z. PURE: the entity
   // keeps vanilla tick state (the tick hook samples the glide at tick time), so x - xo is a real tick of movement (walk
   // animation, body turn) and x != xOld while it moves (every at-rest check). Only the drawn state and overlays use this (D56).
   @Override
   public boolean aeterna$rtPeek(long nowNs) {
      if (!MobInterpolation.renderTimeActive(this.entity, this.aeterna$vanillaSteps)) {
         MobInterpolation.peekResult = MobInterpolation.PEEK_INELIGIBLE;
         return false;
      }
      if (!this.aeterna$rtActive) {
         MobInterpolation.peekResult = MobInterpolation.PEEK_IDLE;
         return false;
      }
      // snapped since the tick placed it (teleport / dismount): vanilla's position until the tick drops the glide
      if (this.aeterna$rtHasApplied && !MobInterpolation.withinEpsilon(
         this.entity.getX(), this.entity.getY(), this.entity.getZ(),
         this.aeterna$rtAppliedX, this.aeterna$rtAppliedY, this.aeterna$rtAppliedZ, 0.25)) {
         MobInterpolation.peekResult = MobInterpolation.PEEK_SNAPPED;
         return false;
      }
      double u = MobInterpolation.progress(nowNs, this.aeterna$rtStartNs, this.aeterna$rtDurationNs);
      MobInterpolation.peekResult = u >= 1.0 ? MobInterpolation.PEEK_PARKED : MobInterpolation.PEEK_GLIDE;
      MobInterpolation.sampleX = MobInterpolation.lerpCoord(this.aeterna$rtStartX, this.aeterna$targetX, u);
      MobInterpolation.sampleY = MobInterpolation.lerpCoord(this.aeterna$rtStartY, this.aeterna$targetY, u);
      MobInterpolation.sampleZ = MobInterpolation.lerpCoord(this.aeterna$rtStartZ, this.aeterna$targetZ, u);
      return true;
   }

   @Override
   public void aeterna$rtCheckArrival(double x, double y, double z, long nowNs, double epsSq) {
      if (!this.aeterna$targetKnown || this.aeterna$targetMeasured || this.aeterna$targetSetNs == 0L) {
         return;
      }
      if (MobInterpolation.withinEpsilon(x, y, z, this.aeterna$targetX, this.aeterna$targetY, this.aeterna$targetZ, epsSq)) {
         this.aeterna$targetMeasured = true;
         MobInterpolation.recordTargetArrival(nowNs - this.aeterna$targetSetNs);
      }
   }
}
