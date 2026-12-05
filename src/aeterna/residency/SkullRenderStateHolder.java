package io.github.aeterna.residency;

import org.jspecify.annotations.Nullable;

// Duck interface mixed into SkullBlockRenderState: links extracted state to its SkullBlockResident.
public interface SkullRenderStateHolder {
   @Nullable SkullBlockResident aeterna$skullResident();

   void aeterna$setSkullResident(@Nullable SkullBlockResident resident);
}
