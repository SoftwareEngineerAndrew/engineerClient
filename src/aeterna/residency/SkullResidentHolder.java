package io.github.aeterna.residency;

import org.jspecify.annotations.Nullable;

/**
 * Mixin duck interface storing {@link SkullBlockResident} directly on {@code SkullBlockEntity}.
 */
public interface SkullResidentHolder {
   @Nullable SkullBlockResident aeterna$skullResident();

   void aeterna$setSkullResident(@Nullable SkullBlockResident resident);
}
