package io.github.aeterna;

import io.github.aeterna.residency.EntityResident;
import org.jspecify.annotations.Nullable;

public interface SubmitHolder {
   SubmitReplay.@Nullable Record aeterna$submitRecord();

   void aeterna$setSubmitRecord(SubmitReplay.@Nullable Record var1);

   int aeterna$poseVersion();

   void aeterna$bumpPoseVersion();

   boolean aeterna$staticPose();

   void aeterna$setStaticPose(boolean var1);

   boolean aeterna$submitStatic();

   void aeterna$setSubmitStatic(boolean var1);

   boolean aeterna$liveRefresh();

   void aeterna$setLiveRefresh(boolean var1);

   @Nullable EntityResident aeterna$resident();

   void aeterna$setResident(@Nullable EntityResident var1);

   boolean aeterna$nametagVisible();

   void aeterna$setNametagVisible(boolean visible);

   boolean aeterna$nametagChecked();

   boolean aeterna$nametagPartial();

   void aeterna$setNametagPartial(boolean partial);

   boolean aeterna$baseIsDiscrete();

   void aeterna$setBaseIsDiscrete(boolean discrete);
}
