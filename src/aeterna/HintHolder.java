package io.github.aeterna;

import io.github.aeterna.residency.SkullBlockResident;
import org.jspecify.annotations.Nullable;

public interface HintHolder {
   VertexReplay.@Nullable Hint aeterna$hint();

   @Nullable SkullBlockResident aeterna$skull();
}
