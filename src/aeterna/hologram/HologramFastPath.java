package io.github.aeterna.hologram;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.CacheHolder;
import io.github.aeterna.Aeterna;
import io.github.aeterna.RenderStateCache;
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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

// Invisible custom-named ArmorStand w/ empty equipment: skips ArmorStandRenderer extract/submit, humanoid layers, shadow probes.
public final class HologramFastPath {
   private static final EquipmentSlot[] EQUIPMENT_SLOTS = {
      EquipmentSlot.HEAD,
      EquipmentSlot.CHEST,
      EquipmentSlot.LEGS,
      EquipmentSlot.FEET,
      EquipmentSlot.MAINHAND,
      EquipmentSlot.OFFHAND
   };

   // A/B switches (Item & Name Tag Engine). Render thread reads.
   // Direct: queue the retained name tag mesh straight from the resident (no SubmitNodeCollector.submitNameTag, no Submit /
   // Text records, no font width per frame); off = the old collector call.
   public static volatile boolean direct = true;
   // Light: looked up when the light-probe block or the client light engine changed; off = every frame.
   public static volatile boolean lightOnChange = true;
   // Deny recheck: a denied stand is re-evaluated every Tunables.hologramRecheckTicks; off = old permanent latch.
   public static volatile boolean denyRecheck = true;

   public static final int D_OFF = 0;
   public static final int D_VISIBLE = 1;
   public static final int D_GLOWING = 2;
   public static final int D_NAME_HIDDEN = 3;
   public static final int D_NO_NAME = 4;
   public static final int D_REMOVED = 5;
   public static final int D_VEHICLE = 6;
   public static final int D_FIRE = 7;
   public static final int D_HIDDEN_BY_EC = 8;
   public static final int D_EQUIPMENT = 9;
   public static final int DENY_COUNT = 10;
   public static final String[] DENY_NAMES = {
      "off", "visible", "glowing", "nameHidden", "noName", "removed", "vehicle", "fire", "ecHidden", "equipment"
   };
   public static final long[] DENIES = new long[DENY_COUNT];
   public static long denyRechecks;
   public static long denyRecovered;
   public static long lightLookups;
   public static long lightBlockChanges;
   public static long directQueued;
   public static long directFallbacks;
   public static long collectorSubmits;

   private HologramFastPath() {
   }

   /** Why a stand is not a hologram (index into DENY_NAMES), -1 = eligible. Same checks, same order as isEligible. */
   public static int denyReason(Entity entity, boolean alreadyCheckedEngineerHide) {
      if (!Aeterna.enabled || !(entity instanceof ArmorStand stand)) {
         return D_OFF;
      }
      CacheHolder holder = (CacheHolder)stand;
      byte flags = holder.aeterna$sharedFlags();
      if ((flags & 32) == 0) {
         return D_VISIBLE;
      }
      if (SpatialVisibilityCache.isGlowingFlagFast(flags)) {
         return D_GLOWING;
      }
      if (!holder.aeterna$customNameVisible()) {
         return D_NAME_HIDDEN;
      }
      if (!holder.aeterna$hasCustomName()) {
         return D_NO_NAME;
      }
      if (stand.isRemoved()) {
         return D_REMOVED;
      }
      if (stand.isVehicle()) {
         return D_VEHICLE;
      }
      if (SpatialVisibilityCache.isDisplayFireFast(stand)) {
         return D_FIRE;
      }
      if (!alreadyCheckedEngineerHide && com.engineerclient.culling.EntityVisibilityBridge.shouldHideByEngineerClient(stand)) {
         return D_HIDDEN_BY_EC;
      }
      return hasEmptyEquipment(stand) ? -1 : D_EQUIPMENT;
   }

   /** Pure: may a denied stand be re-evaluated this tick? (old behaviour = never). */
   public static boolean mayRecheckDenied(boolean recheck, long nowTick, long deniedTick, int intervalTicks) {
      return recheck && nowTick - deniedTick >= Math.max(1, intervalTicks);
   }

   /**
    * Value half of the stand's light key, vanilla's own probe inputs (LightProbeKey): the eye block lerped from xo/yo/zo (was the
    * render position's xOld/yOld/zOld, which absSnapTo-style writes split from it), or a marker's box size class; the identity half
    * is LightProbeKey.probeObject (a marker stand's position object).
    */
   public static long lightProbeKey(Entity e, float pt) {
      return io.github.aeterna.LightProbeKey.probeKey(e, pt);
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
      if (!Aeterna.enabled || !(entity instanceof ArmorStand stand)) {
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

   public static void refreshHologramMetadata(EntityResident resident, ArmorStand stand, EntityRenderer<?, ?> renderer, float partialTick) {
      EntityRendererInvoker invoker = (EntityRendererInvoker)renderer;
      boolean show = invoker.aeterna$shouldShowName(stand, 0.0)
         && !com.engineerclient.render.ScoreboardNametags.dinnerbone(stand);
      Component displayName = show ? invoker.aeterna$getNameTag(stand) : null;
      resident.cachedNameTag = displayName;
      resident.hasNameTag = displayName != null;
      resident.cachedNameAttachment = stand.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, stand.getYRot(partialTick));
      resident.lightEpoch = RenderStateCache.lightEpoch();
      resident.cachedLightCoords = ((EntityRenderer)renderer).getPackedLightCoords(stand, partialTick);
      resident.cachedDiscrete = stand.isDiscrete();
      resident.lightProbeKey = lightProbeKey(stand, partialTick);
      resident.lightProbe = io.github.aeterna.LightProbeKey.probeObject(stand);
      lightLookups++;
      resident.markNameBuilt();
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
      Entity e = resident.entity;
      double range = e instanceof LivingEntity living ? living.getAttributeValue(Attributes.NAME_TAG_DISTANCE) : 64.0;
      if (name == null || distSq >= range * range) {
         return;
      }
      Vec3 attachment = resident.cachedNameAttachment;
      if (attachment == null) {
         return;
      }
      float pt = SpatialVisibilityCache.partialTick();
      double ex = Mth.lerp(pt, e.xOld, e.getX());
      double ey = Mth.lerp(pt, e.yOld, e.getY());
      double ez = Mth.lerp(pt, e.zOld, e.getZ());
      if (e instanceof ArmorStand stand) {
         long key = lightProbeKey(stand, pt);
         Object probe = io.github.aeterna.LightProbeKey.probeObject(stand);
         int epoch = RenderStateCache.lightEpoch();
         EntityRenderer<?, ?> renderer = resident.cachedRenderer;
         if (!lightOnChange || key != resident.lightProbeKey || probe != resident.lightProbe || epoch != resident.lightEpoch
            || !io.github.aeterna.LightProbeKey.levelsKeyable(renderer)) {
            resident.lightProbeKey = key;
            resident.lightProbe = probe;
            resident.lightEpoch = epoch;
            if (renderer != null) {
               @SuppressWarnings({"unchecked", "rawtypes"})
               int light = ((EntityRenderer)renderer).getPackedLightCoords(stand, pt);
               resident.cachedLightCoords = light;
               lightBlockChanges++;
               lightLookups++;
            }
         }
      }
      poseStack.pushPose();
      poseStack.translate(ex - camX, ey - camY, ez - camZ);
      Component starCheckName = e.getCustomName() != null ? e.getCustomName() : name;
      boolean seeThrough = !resident.cachedDiscrete && io.github.aeterna.culling.NameTagVisibility.residentTagSeeThrough(e, starCheckName);
      if (direct && io.github.aeterna.HologramNameTags.submitDirect(poseStack, attachment, name, seeThrough, resident.cachedLightCoords, camera)) {
         directQueued++;
      } else {
         if (direct) {
            directFallbacks++;
         }
         collectorSubmits++;
         collector.submitNameTag(poseStack, attachment, 0, name, seeThrough, resident.cachedLightCoords, camera);
      }
      poseStack.popPose();
   }
}
