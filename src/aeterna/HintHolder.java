package io.github.aeterna;

import io.github.aeterna.residency.SkullBlockResident;
import org.jspecify.annotations.Nullable;

public interface HintHolder {
   VertexReplay.@Nullable Hint aeterna$hint();

   @Nullable SkullBlockResident aeterna$skull();

   // ReplayRoute.owner when the submit was made: its prepare is timed into that entity's route (sampled frames only)
   @Nullable Object aeterna$costSlot();
}
