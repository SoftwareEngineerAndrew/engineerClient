package io.github.aeterna.mixin;
import io.github.aeterna.*; import io.github.aeterna.residency.EntityResident; import net.minecraft.client.renderer.entity.state.EntityRenderState; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*;

@Mixin(EntityRenderState.class)
abstract class EntityRenderStateHashMixin implements FastHashHolder, SubmitHolder {
   @Unique private int aeterna$idHash, aeterna$poseVersion = 1;
   @Unique private SubmitReplay.@Nullable Record aeterna$submitRecord;
   @Unique private boolean aeterna$staticPose, aeterna$movingPaced, aeterna$nametagChecked, aeterna$nametagPartial, aeterna$baseIsDiscrete;
   @Unique private boolean aeterna$nametagVisible = true;
   @Unique private @Nullable EntityResident aeterna$resident;

   @Override public int aeterna$idHash() {
      int h = this.aeterna$idHash;
      if (h == 0) { h = System.identityHashCode(this); if (h == 0) h = 1; this.aeterna$idHash = h; }
      return h;
   }
   @Override public SubmitReplay.@Nullable Record aeterna$submitRecord() { return this.aeterna$submitRecord; }
   @Override public void aeterna$setSubmitRecord(SubmitReplay.@Nullable Record r) { this.aeterna$submitRecord = r; }
   @Override public int aeterna$poseVersion() { return this.aeterna$poseVersion; }
   @Override public void aeterna$bumpPoseVersion() { this.aeterna$poseVersion++; }
   @Override public boolean aeterna$staticPose() { return this.aeterna$staticPose; }
   @Override public void aeterna$setStaticPose(boolean s) { this.aeterna$staticPose = s; }
   @Override public boolean aeterna$movingPaced() { return this.aeterna$movingPaced; }
   @Override public void aeterna$setMovingPaced(boolean m) { this.aeterna$movingPaced = m; }
   @Override public @Nullable EntityResident aeterna$resident() { return this.aeterna$resident; }
   @Override public void aeterna$setResident(@Nullable EntityResident r) { this.aeterna$resident = r; }
   @Override public boolean aeterna$nametagVisible() { return this.aeterna$nametagVisible; }
   @Override public void aeterna$setNametagVisible(boolean v) { this.aeterna$nametagVisible = v; this.aeterna$nametagChecked = true; }
   @Override public boolean aeterna$nametagChecked() { return this.aeterna$nametagChecked; }
   @Override public boolean aeterna$nametagPartial() { return this.aeterna$nametagPartial; }
   @Override public void aeterna$setNametagPartial(boolean p) { this.aeterna$nametagPartial = p; }
   @Override public boolean aeterna$baseIsDiscrete() { return this.aeterna$baseIsDiscrete; }
   @Override public void aeterna$setBaseIsDiscrete(boolean d) { this.aeterna$baseIsDiscrete = d; }
}
