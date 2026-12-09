package io.github.aeterna;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.gpu.RetainedTextEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;

/**
 * Resident hologram name tags straight into the retained text engine: the same pose, layout keys, colors, light and display
 * modes as vanilla SubmitNodeCollection.submitNameTag (+ the TextFeatureRenderer submit it creates), without the Submit / Text
 * records and the collector round trip. Every frame a moving hologram costs one PoseStack transform and one instance record;
 * its mesh is shared with every other frame, light and position.
 */
public final class HologramNameTags {
   private HologramNameTags() {
   }

   /** = the PoseStack ops of SubmitNodeCollection.submitNameTag on top of {@code poseStack}'s current pose. Pinned by the tests. */
   public static void applyNameTagPose(PoseStack poseStack, Vec3 attachment, Quaternionfc cameraOrientation) {
      poseStack.translate(attachment.x, attachment.y + 0.5, attachment.z);
      poseStack.rotate(cameraOrientation);
      poseStack.scale(0.025F, -0.025F, 0.025F);
   }

   /** vanilla's text alpha for a background alpha (SubmitNodeCollection.submitNameTag). */
   public static float textAlpha(float backgroundAlpha) {
      return Math.max((backgroundAlpha + 0.75F) * 0.5F, 0.5F);
   }

   /** false = nothing queued (engine off / not retainable): caller submits through the collector as before. */
   public static boolean submitDirect(
      PoseStack poseStack, Vec3 attachment, Component name, boolean seeThrough, int light, CameraRenderState camera
   ) {
      if (!RetainedTextEngine.isActive() || StateVerifier.active) {
         return false;
      }
      Minecraft mc = Minecraft.getInstance();
      Font font = mc.font;
      FormattedCharSequence seq = name.getVisualOrderText();
      int width = TextLayoutCache.cachedWidth(name);
      if (width < 0) {
         width = font.width(name);
         TextLayoutCache.storeWidth(name, width);
      }
      float x = -width / 2.0F;
      float backgroundAlpha = mc.gameRenderer.gameRenderState().optionsRenderState.getBackgroundOpacity(0.25F);
      int backgroundColor = ARGB.color(backgroundAlpha, -16777216);
      int textColor = ARGB.color(textAlpha(backgroundAlpha), -1);
      TextLayoutCache.Layout main;
      TextLayoutCache.Layout behind = null;
      RetainedTextEngine.Mesh mainMesh;
      RetainedTextEngine.Mesh behindMesh = null;
      if (seeThrough) {
         main = TextLayoutCache.layoutFor(seq, x, 0.0F, -1, 0, false, 0, font, true);
         behind = TextLayoutCache.layoutFor(seq, x, 0.0F, textColor, backgroundColor, false, 0, font, true);
         if (main == null || behind == null) {
            RetainedTextEngine.REASONS[RetainedTextEngine.R_SCRAMBLED]++;
            return false;
         }
         mainMesh = NameTagReplay.retainedMesh(main, DisplayMode.NORMAL);
         behindMesh = NameTagReplay.retainedMesh(behind, DisplayMode.SEE_THROUGH);
         if (mainMesh == null || behindMesh == null) {
            return false;
         }
      } else {
         main = TextLayoutCache.layoutFor(seq, x, 0.0F, textColor, backgroundColor, false, 0, font, true);
         if (main == null) {
            RetainedTextEngine.REASONS[RetainedTextEngine.R_SCRAMBLED]++;
            return false;
         }
         mainMesh = NameTagReplay.retainedMesh(main, DisplayMode.NORMAL);
         if (mainMesh == null) {
            return false;
         }
      }
      poseStack.pushPose();
      applyNameTagPose(poseStack, attachment, camera.orientation);
      Matrix4f pose = poseStack.last().pose();
      if (seeThrough) {
         NameTagReplay.queueRetained(main, mainMesh, DisplayMode.NORMAL, pose, LightCoordsUtil.lightCoordsWithEmission(light, 2));
         NameTagReplay.queueRetained(behind, behindMesh, DisplayMode.SEE_THROUGH, pose, light);
      } else {
         NameTagReplay.queueRetained(main, mainMesh, DisplayMode.NORMAL, pose, light);
      }
      poseStack.popPose();
      return true;
   }
}
