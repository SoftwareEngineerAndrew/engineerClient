package io.github.aeterna;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.gpu.RetainedTextEngine;
import io.github.aeterna.mixin.SubmitNodeCollectionInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.jspecify.annotations.Nullable;

/**
 * Resident hologram name tags straight into the retained text engine: the same pose, light and display modes as vanilla
 * SubmitNodeCollection.submitNameTag, each part's text built by vanilla's nameTag factory, without the collector round trip. Every frame a moving hologram costs one PoseStack transform and one instance record;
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
      poseStack.pushPose();
      applyNameTagPose(poseStack, attachment, camera.orientation);
      Matrix4f pose = poseStack.last().pose();
      // Parts come from vanilla's factory so its content mixins (Hide Nametag Background, Shadowed Nametag) apply here too.
      boolean queued;
      if (seeThrough) {
         queued = queue(
            SubmitNodeCollectionInvoker.aeterna$nameTag(
               pose, x, 0.0F, seq, LightCoordsUtil.lightCoordsWithEmission(light, 2), -1, 0, DisplayMode.NORMAL
            ),
            SubmitNodeCollectionInvoker.aeterna$nameTag(pose, x, 0.0F, seq, light, textColor, backgroundColor, DisplayMode.SEE_THROUGH),
            font
         );
      } else {
         queued = queue(
            SubmitNodeCollectionInvoker.aeterna$nameTag(pose, x, 0.0F, seq, light, textColor, backgroundColor, DisplayMode.NORMAL), null, font
         );
      }
      poseStack.popPose();
      return queued;
   }

   // All parts or none: a part the engine can't retain sends the whole tag back to the collector.
   private static boolean queue(Submit first, @Nullable Submit second, Font font) {
      TextLayoutCache.Layout firstLayout = layout(first, font);
      if (firstLayout == null) {
         return false;
      }
      RetainedTextEngine.Mesh firstMesh = NameTagReplay.retainedMesh(firstLayout, first.displayMode());
      if (firstMesh == null) {
         return false;
      }
      TextLayoutCache.Layout secondLayout = null;
      RetainedTextEngine.Mesh secondMesh = null;
      if (second != null) {
         secondLayout = layout(second, font);
         if (secondLayout == null) {
            return false;
         }
         secondMesh = NameTagReplay.retainedMesh(secondLayout, second.displayMode());
         if (secondMesh == null) {
            return false;
         }
      }
      NameTagReplay.queueRetained(firstLayout, firstMesh, first.displayMode(), first.pose(), first.lightCoords());
      if (second != null) {
         NameTagReplay.queueRetained(secondLayout, secondMesh, second.displayMode(), second.pose(), second.lightCoords());
      }
      return true;
   }

   private static TextLayoutCache.@Nullable Layout layout(Submit part, Font font) {
      if (!(part.content() instanceof Text text) || text.outlineColor() != 0) {
         RetainedTextEngine.REASONS[RetainedTextEngine.R_OUTLINE]++;
         return null;
      }
      TextLayoutCache.Layout layout = TextLayoutCache.layoutFor(text, font, true);
      if (layout == null) {
         RetainedTextEngine.REASONS[RetainedTextEngine.R_SCRAMBLED]++;
      }
      return layout;
   }
}
