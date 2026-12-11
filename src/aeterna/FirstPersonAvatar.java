package io.github.aeterna;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.jspecify.annotations.Nullable;

/**
 * Q06: LevelExtractor.extractPlayerState runs the full AvatarRenderer extract of the local player on every frame (equipment, arm
 * poses, cape, flight, name tag, scale: prof 1210-201252, 63% of extractPlayerState's 3.60% of render samples) to fill
 * PlayerRenderState.avatarRenderState. In first person, with the camera on the player and the player not also drawn in the world
 * (camera not detached, not sleeping: LevelExtractor.extractVisibleEntities then skips it), that state is read ONLY by:
 *   FirstPersonHandsAndItemsRenderer (skin via EntityRenderDispatcher.getRenderer, entityType for its generic overload, isInvisible, lightCoords, mainArm,
 *     currentSwing, swingAnimation, isUsingItem, useItemHand, xRot, showLeftSleeve, showRightSleeve, isAutoSpinAttack,
 *     ticksSinceKineticHitFeedback), ScreenEffectRenderer (isSpectator)  -- 26.3 javap, every getfield on the state;
 *   installed mods: Debugify mc127970 (isAutoSpinAttack); EngineerClient HeldItemRenderMixin (currentSwing).
 * So in that case a separate state gets exactly those fields, each with the call vanilla's extract chain makes for it at the same
 * point of the frame (EntityRenderer / LivingEntityRenderer / ArmedEntityRenderState / HumanoidMobRenderer / AvatarRenderer
 * bytecode, cited per field below). Any other case, or the setting off, is vanilla's extract. Shadow (debug) runs vanilla's
 * extract too and counts every field that differs.
 */
public final class FirstPersonAvatar {
   public static volatile boolean enabled = true;
   public static volatile boolean shadow;

   public static long minimal;
   public static long vanilla;
   public static long shadowChecks;
   public static long shadowMismatches;

   private static @Nullable AvatarRenderState state;
   private static @Nullable EntityRenderer<?, ?> stateRenderer;

   private FirstPersonAvatar() {
   }

   /** The camera shows the player in first person and the world extract does not also draw it this frame. */
   public static boolean eligible(LocalPlayer player, Camera camera) {
      return enabled && camera.entity() == player && !camera.isDetached() && !player.isSleeping()
         && Minecraft.getInstance().options.getCameraType().isFirstPerson();
   }

   /** Null = not eligible / not an avatar renderer: the caller runs vanilla's extract. */
   @SuppressWarnings({"unchecked", "rawtypes"})
   public static @Nullable AvatarRenderState extract(LocalPlayer player, float pt) {
      EntityRenderer<?, ?> r = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(player);
      if (!(r instanceof LivingEntityRenderer living)) {
         return null;
      }
      AvatarRenderState s = state;
      if (s == null || stateRenderer != r) {
         EntityRenderState fresh = ((EntityRenderer)r).createRenderState();
         if (!(fresh instanceof AvatarRenderState a)) {
            return null;
         }
         s = a;
         state = a;
         stateRenderer = r;
      }
      // AvatarRenderer.extractRenderState: skin = ClientAvatarEntity.getSkin(); sleeves = isModelPartShown; isSpectator
      s.skin = ((ClientAvatarEntity)player).getSkin();
      s.showLeftSleeve = player.isModelPartShown(PlayerModelPart.LEFT_SLEEVE);
      s.showRightSleeve = player.isModelPartShown(PlayerModelPart.RIGHT_SLEEVE);
      s.isSpectator = player.isSpectator();
      // EntityRenderer.extractRenderState: entityType = getType() (EntityRenderDispatcher.getRenderer(S) resolves by it);
      // isInvisible = isInvisible(); lightCoords = getPackedLightCoords(e, pt) (public final)
      s.entityType = player.getType();
      s.isInvisible = player.isInvisible();
      s.lightCoords = ((EntityRenderer)r).getPackedLightCoords(player, pt);
      // LivingEntityRenderer.extractRenderState: xRot = getXRot(pt), negated when isEntityUpsideDown; isAutoSpinAttack;
      // ticksSinceKineticHitFeedback = getTicksSinceLastKineticHitFeedback(pt)
      float xRot = player.getXRot(pt);
      s.isUpsideDown = living.isEntityUpsideDown(player);
      s.xRot = s.isUpsideDown ? xRot * -1.0F : xRot;
      s.isAutoSpinAttack = player.isAutoSpinAttack();
      s.ticksSinceKineticHitFeedback = player.getTicksSinceLastKineticHitFeedback(pt);
      // ArmedEntityRenderState.extractArmedEntityRenderState: mainArm, currentSwing, swingAnimation(pt)
      s.mainArm = player.getMainArm();
      s.currentSwing = player.getCurrentSwing();
      s.swingAnimation = player.getSwingAnimation(pt);
      // HumanoidMobRenderer.extractHumanoidRenderState: useItemHand = getUsedItemHand(); isUsingItem
      s.useItemHand = player.getUsedItemHand();
      s.isUsingItem = player.isUsingItem();
      minimal++;
      return s;
   }

   /** Shadow: the fields first person reads, minimal vs vanilla's full extract of the same frame. */
   public static void compare(AvatarRenderState mine, EntityRenderState full) {
      shadowChecks++;
      if (!(full instanceof AvatarRenderState v)) {
         shadowMismatches++;
         Aeterna.LOG.warn("[FPAVATAR][SHADOW] vanilla state is {}", full.getClass().getSimpleName());
         return;
      }
      StringBuilder diff = null;
      diff = field(diff, "skin", mine.skin.equals(v.skin));
      diff = field(diff, "entityType", mine.entityType == v.entityType);
      diff = field(diff, "isInvisible", mine.isInvisible == v.isInvisible);
      diff = field(diff, "lightCoords", mine.lightCoords == v.lightCoords);
      diff = field(diff, "mainArm", mine.mainArm == v.mainArm);
      diff = field(diff, "currentSwing", java.util.Objects.equals(mine.currentSwing, v.currentSwing));
      diff = field(diff, "swingAnimation", Float.compare(mine.swingAnimation, v.swingAnimation) == 0);
      diff = field(diff, "isUsingItem", mine.isUsingItem == v.isUsingItem);
      diff = field(diff, "useItemHand", mine.useItemHand == v.useItemHand);
      diff = field(diff, "xRot", Float.compare(mine.xRot, v.xRot) == 0);
      diff = field(diff, "showLeftSleeve", mine.showLeftSleeve == v.showLeftSleeve);
      diff = field(diff, "showRightSleeve", mine.showRightSleeve == v.showRightSleeve);
      diff = field(diff, "isSpectator", mine.isSpectator == v.isSpectator);
      diff = field(diff, "isAutoSpinAttack", mine.isAutoSpinAttack == v.isAutoSpinAttack);
      diff = field(diff, "ticksSinceKineticHitFeedback", Float.compare(mine.ticksSinceKineticHitFeedback, v.ticksSinceKineticHitFeedback) == 0);
      if (diff != null) {
         shadowMismatches++;
         Aeterna.LOG.warn("[FPAVATAR][SHADOW] differs: {} (light mine={} vanilla={}, xRot mine={} vanilla={})", diff, mine.lightCoords, v.lightCoords, mine.xRot, v.xRot);
      }
   }

   private static @Nullable StringBuilder field(@Nullable StringBuilder diff, String name, boolean same) {
      if (same) {
         return diff;
      }
      StringBuilder b = diff == null ? new StringBuilder() : diff.append(',');
      return b.append(name);
   }

   public static final String[] COUNTERS = {"minimal", "vanilla", "shadowChecks", "shadowMismatches"};

   public static long[] counters() {
      return new long[] {minimal, vanilla, shadowChecks, shadowMismatches};
   }
}
