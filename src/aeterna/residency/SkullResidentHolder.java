package io.github.aeterna.residency;

import org.jspecify.annotations.Nullable;

public interface SkullResidentHolder {
   @Nullable SkullBlockResident aeterna$skullResident();

   void aeterna$setSkullResident(@Nullable SkullBlockResident resident);
}
