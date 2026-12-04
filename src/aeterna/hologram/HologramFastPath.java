package io.github.aeterna.hologram;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.CacheHolder;
import io.github.aeterna.Aeterna;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

/**
 * Lightweight fast path for invisible custom-named ArmorStand holograms with empty equipment.
 * Skips {@code ArmorStandRenderer.extractRenderState}, {@code HumanoidMobRenderer} layer prep,
 * {@code ArmorStandRenderer.submit}, armor/head/hand layers, and shadow probes completely.
 */
public final class HologramFastPath {
   private static final EquipmentSlot[] EQUIPMENT_SLOTS = {
      EquipmentSlot.HEAD,
      EquipmentSlot.CHEST,
      EquipmentSlot.LEGS,
      EquipmentSlot.FEET,
      EquipmentSlot.MAINHAND,
      EquipmentSlot.OFFHAND
   };

   private HologramFastPath() {
   }

   public static boolean isEligible(Entity entity) {
      return isEligible(entity, false);
   }

   public static boolean isEligible(Entity entity, boolean alreadyCheckedEngineerHide) {
      return isEligibleFlags(entity, alreadyCheckedEngineerHide) && hasEmptyEquipment((ArmorStand)entity);
   }

   public static boolean isEligibleFlags(Entity entity) {
      return isEligibleFlags(entity, false);
   }

   public static boolean isEligibleFlags(Entity entity, boolean alreadyCheckedEngineerHide) {
      if (!Aeterna.enabled || !Aeterna.hologramFastPath || !(entity instanceof ArmorStand stand)) {
         return false;
      }
      CacheHolder holder = (CacheHolder)stand;
      byte flags = holder.aeterna$sharedFlags();
      return (flags & 32) != 0
         && !SpatialVisibilityCache.isGlowingFlagFast(flags)
         && holder.aeterna$customNameVisible()
         && holder.aeterna$hasCustomName()
         && !stand.isRemoved()
         && !stand.isVehicle()
         && !SpatialVisibilityCache.isDisplayFireFast(stand)
         && (alreadyCheckedEngineerHide || !com.engineerclient.culling.EntityVisibilityBridge.shouldHideByEngineerClient(stand));
   }

   public static boolean hasEmptyEquipment(ArmorStand stand) {
      for (int i = 0; i < EQUIPMENT_SLOTS.length; i++) {
         if (!stand.getItemBySlot(EQUIPMENT_SLOTS[i]).isEmpty()) {
            return false;
         }
      }
      return true;
   }

   public static void refreshHologramMetadata(EntityResident resident, ArmorStand stand, EntityRenderer<?, ?> renderer, float partialTick, long now) {
      EntityRendererInvoker invoker = (EntityRendererInvoker)renderer;
      boolean show = invoker.aeterna$shouldShowName(stand, 0.0)
         && !com.engineerclient.render.ScoreboardNametags.dinnerbone(stand);
      Component displayName = show ? invoker.aeterna$getNameTag(stand) : null;
      resident.cachedNameTag = displayName;
      resident.hasNameTag = displayName != null;
      resident.cachedNameAttachment = stand.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, stand.getYRot(partialTick));
      double maxDist = stand.getAttributeValue(Attributes.NAME_TAG_DISTANCE);
      resident.nameRangeSq = maxDist * maxDist;
      resident.cachedLightCoords = ((EntityRenderer)renderer).getPackedLightCoords(stand, partialTick);
      resident.cachedDiscrete = stand.isDiscrete();
      resident.nextNameOrLightCheckTick = now + 5L;
      resident.dirtyName = false;
   }

   public static void submitHologramNameTag(
      EntityResident resident,
      PoseStack poseStack,
      SubmitNodeCollector collector,
      CameraRenderState camera,
      double camX,
      double camY,
      double camZ,
      double distSq
   ) {
      Component name = resident.cachedNameTag;
      if (name == null || distSq >= resident.nameRangeSq) {
         return;
      }
      Vec3 attachment = resident.cachedNameAttachment;
      if (attachment == null) {
         return;
      }
      Entity e = resident.entity;
      float pt = SpatialVisibilityCache.partialTick();
      double ex = Mth.lerp(pt, e.xOld, e.getX());
      double ey = Mth.lerp(pt, e.yOld, e.getY());
      double ez = Mth.lerp(pt, e.zOld, e.getZ());
      poseStack.pushPose();
      poseStack.translate(ex - camX, ey - camY, ez - camZ);
      Component starCheckName = e.getCustomName() != null ? e.getCustomName() : name;
      boolean seeThrough = !resident.cachedDiscrete
         && !(Aeterna.partialNametagOcclusion
            && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
            && io.github.aeterna.culling.NameTagVisibility.nametagState(
               e,
               starCheckName,
               Aeterna.alwaysShowStarredThroughWalls && io.github.aeterna.culling.NameTagVisibility.isStarredEntity(e, starCheckName)
            ) == io.github.aeterna.culling.NameTagVisibility.NAMETAG_PARTIAL);
      collector.submitNameTag(poseStack, attachment, 0, name, seeThrough, resident.cachedLightCoords, camera);
      poseStack.popPose();
   }
}
