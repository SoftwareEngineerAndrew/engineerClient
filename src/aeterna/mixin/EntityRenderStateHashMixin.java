package io.github.aeterna.mixin;

import io.github.aeterna.FastHashHolder;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.residency.EntityResident;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityRenderState.class)
abstract class EntityRenderStateHashMixin implements FastHashHolder, SubmitHolder {
   @Unique
   private int aeterna$idHash;

   @Unique
   private SubmitReplay.@Nullable Record aeterna$submitRecord;

   @Unique
   private int aeterna$poseVersion = 1;

   @Unique
   private boolean aeterna$staticPose;

   @Unique
   private boolean aeterna$submitStatic;

   @Unique
   private boolean aeterna$liveRefresh;

   @Unique
   private @Nullable EntityResident aeterna$resident;

   @Unique
   private boolean aeterna$nametagVisible = true;

   @Unique
   private boolean aeterna$nametagChecked;

   @Unique
   private boolean aeterna$nametagPartial;

   @Unique
   private boolean aeterna$baseIsDiscrete;

   @Override
   public int aeterna$idHash() {
      int h = this.aeterna$idHash;
      if (h == 0) {
         h = System.identityHashCode(this);
         if (h == 0) {
            h = 1;
         }
         this.aeterna$idHash = h;
      }
      return h;
   }

   @Override
   public SubmitReplay.@Nullable Record aeterna$submitRecord() {
      return this.aeterna$submitRecord;
   }

   @Override
   public void aeterna$setSubmitRecord(SubmitReplay.@Nullable Record record) {
      this.aeterna$submitRecord = record;
   }

   @Override
   public int aeterna$poseVersion() {
      return this.aeterna$poseVersion;
   }

   @Override
   public void aeterna$bumpPoseVersion() {
      this.aeterna$poseVersion++;
   }

   @Override
   public boolean aeterna$staticPose() {
      return this.aeterna$staticPose;
   }

   @Override
   public void aeterna$setStaticPose(boolean staticPose) {
      this.aeterna$staticPose = staticPose;
   }

   @Override
   public boolean aeterna$submitStatic() {
      return this.aeterna$submitStatic;
   }

   @Override
   public void aeterna$setSubmitStatic(boolean submitStatic) {
      this.aeterna$submitStatic = submitStatic;
   }

   @Override
   public boolean aeterna$liveRefresh() {
      return this.aeterna$liveRefresh;
   }

   @Override
   public void aeterna$setLiveRefresh(boolean liveRefresh) {
      this.aeterna$liveRefresh = liveRefresh;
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
   public boolean aeterna$nametagVisible() {
      return this.aeterna$nametagVisible;
   }

   @Override
   public void aeterna$setNametagVisible(boolean visible) {
      this.aeterna$nametagVisible = visible;
      this.aeterna$nametagChecked = true;
   }

   @Override
   public boolean aeterna$nametagChecked() {
      return this.aeterna$nametagChecked;
   }

   @Override
   public boolean aeterna$nametagPartial() {
      return this.aeterna$nametagPartial;
   }

   @Override
   public void aeterna$setNametagPartial(boolean partial) {
      this.aeterna$nametagPartial = partial;
   }

   @Override
   public boolean aeterna$baseIsDiscrete() {
      return this.aeterna$baseIsDiscrete;
   }

   @Override
   public void aeterna$setBaseIsDiscrete(boolean discrete) {
      this.aeterna$baseIsDiscrete = discrete;
   }
}
