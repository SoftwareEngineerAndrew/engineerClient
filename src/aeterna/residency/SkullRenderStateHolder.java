package io.github.aeterna.residency;

import org.jspecify.annotations.Nullable;

/**
 * Duck interface on {@code SkullBlockRenderState} tying extracted state to its {@link SkullBlockResident}.
 */
public interface SkullRenderStateHolder {
   @Nullable SkullBlockResident aeterna$skullResident();

   void aeterna$setSkullResident(@Nullable SkullBlockResident resident);
}
