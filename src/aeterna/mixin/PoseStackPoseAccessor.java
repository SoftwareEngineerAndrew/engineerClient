package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Retained item instances: whether PoseStack.Pose.transformNormal normalizes (false after a non-uniform scale).
@Mixin(PoseStack.Pose.class)
public interface PoseStackPoseAccessor {
   @Accessor("trustedNormals")
   boolean aeterna$trustedNormals();
}
