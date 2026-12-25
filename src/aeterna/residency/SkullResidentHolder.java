package io.github.aeterna.residency;

import org.jspecify.annotations.Nullable;

// mixin duck on SkullBlockEntity
public interface SkullResidentHolder {
   @Nullable SkullBlockResident aeterna$skullResident();

   void aeterna$setSkullResident(@Nullable SkullBlockResident resident);
}
