package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.hologram.HologramFastPath;
import io.github.aeterna.mixin.AvatarRendererInvoker;
import io.github.aeterna.mixin.DisplayAccessor;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Display.BillboardConstraints;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

public final class RenderStateCache {
   private static int epoch;
   public static long hits;
   public static long rebuilt;
   public static long stored;
   private static final int SLOW_CHECK_TICKS = 5;
   private static final int ANIMATION_VALUES = 6;
   private static final float[] ANIM_A = new float[ANIMATION_VALUES];
   private static final float[] ANIM_B = new float[ANIMATION_VALUES];
   private static boolean frameShadows;
   private static boolean frameFirstPerson;

   private RenderStateCache() {
   }

   public static void newFrame() {
      Minecraft mc = Minecraft.getInstance();
      frameShadows = mc.options.entityShadows().get();
      frameFirstPerson = mc.options.getCameraType().isFirstPerson();
      RefreshRatePacer.beginFrame(mc.getWindow());
   }

   public static void invalidateAll() {
      epoch++;
   }

   public static int currentEpoch() {
      return epoch;
   }

   public static void invalidate(@Nullable Object entity) {
      if (entity instanceof CacheHolder holder) {
         holder.aeterna$setEntry(null);
      }
   }

   public static boolean sameValue(@Nullable Object a, @Nullable Object b) {
      return a instanceof ItemStack first && b instanceof ItemStack second ? ItemStack.matches(first, second) : Objects.equals(a, b);
   }

   public static @Nullable EntityRenderState reuse(Entity entity, float partialTick) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder)) {
         return null;
      }

      RenderStateCache.Entry entry = holder.aeterna$entry();
      if (entry == null) {
         return null;
      }

      Level level = entity.level();
      long now = level.getGameTime();
      EntityRenderState state = entry.state;
      if (entry.epoch != epoch
         || entry.shadows != frameShadows
         || entry.level != level
         || entity.isInvisible() != state.isInvisible
         || SpatialVisibilityCache.isDisplayFireFast(entity) != state.displayFireAnimation
         || entity.getVehicle() != entry.vehicle
         || entity.isVehicle()
         || entity.isRemoved()) {
         holder.aeterna$setEntry(null);
         return null;
      }

      Minecraft mc = Minecraft.getInstance();
      EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
      if (entry.movingPaced) {
         if (!Aeterna.refreshRateCap
            || StateVerifier.active
            || entity == dispatcher.crosshairPickEntity
            || (entity == mc.getCameraEntity() && !(entity instanceof LocalPlayer && frameFirstPerson))) {
            holder.aeterna$setEntry(null);
            return null;
         }
         if (RefreshRatePacer.shouldUpdate(entry.lastAnimUpdateNs)) {
            // Reuse existing RenderState in-place when safe to avoid allocating fresh AvatarRenderState/Entry at 240+ Hz.
            if (entry.renderer == null
               || !(state instanceof LivingEntityRenderState)
               || (entity instanceof ClientAvatarEntity avatar && state instanceof AvatarRenderState avatarState && !avatarState.skin.equals(avatar.getSkin()))) {
               holder.aeterna$setEntry(null);
               return null;
            }
            ((EntityRendererInvoker)entry.renderer).aeterna$extractRenderState(entity, state, partialTick);
            ((EntityRendererInvoker)entry.renderer).aeterna$finalizeRenderState(entity, state);
            if (!canCache(entity, state, mc, now)) {
               holder.aeterna$setEntry(null);
               return null;
            }
            if (state instanceof SubmitHolder stateHolder) {
               stateHolder.aeterna$setStaticPose(false);
               stateHolder.aeterna$setMovingPaced(true);
               stateHolder.aeterna$bumpPoseVersion();
               applyNametagVisibility(entity, state, stateHolder);
            }
            long nextNs = RefreshRatePacer.nextTimestamp(entity.getId(), entry.lastAnimUpdateNs);
            entry.lastAnimUpdateNs = nextNs;
            holder.aeterna$setAnimUpdateNs(nextNs);
            rebuilt++;
            return state;
         }
         // Sub-refresh frame: keep cached limb pose, lerp pos every frame -> no camera/strafe judder.
         state.x = Mth.lerp(partialTick, entity.xOld, entity.getX());
         state.y = Mth.lerp(partialTick, entity.yOld, entity.getY());
         state.z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
         if (dispatcher.camera != null) {
            state.distanceToCameraSq = dispatcher.distanceToSqr(entity);
         }
         if (state instanceof SubmitHolder stateHolder) {
            applyNametagVisibility(entity, state, stateHolder);
         }
         hits++;
         return state;
      }

      if (!isAt(entity, entry)) {
         if (EntityResident.isRigidCandidate(entity)
            && entity.getXRot() == entry.xRot
            && sameYaw(entity, entry)
            && isSettled(entity, mc, dispatcher, now)) {
            entry.x = entity.getX();
            entry.y = entity.getY();
            entry.z = entity.getZ();
            state.x = Mth.lerp(partialTick, entity.xOld, entity.getX());
            state.y = Mth.lerp(partialTick, entity.yOld, entity.getY());
            state.z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
         } else {
            holder.aeterna$setEntry(null);
            return null;
         }
      }
      if (now >= entry.expires) {
         holder.aeterna$clearEntryOnly();
         return null;
      }

      if (!isSettled(entity, mc, dispatcher, now)) {
         holder.aeterna$setEntry(null);
         return null;
      }

      if (state instanceof DisplayEntityRenderState displayState && displayState.renderState != ((Display)entity).renderState()) {
         holder.aeterna$setEntry(null);
         return null;
      }

      if (entity instanceof LivingEntity living) {
         float[] anim = entry.animation;
         if (anim == null) {
            if (!isZeroAnimation(living, partialTick)) {
               holder.aeterna$setEntry(null);
               return null;
            }
         } else if (!matchesAnimation(anim, living, partialTick)) {
            holder.aeterna$setEntry(null);
            return null;
         }
      }

      EntityRenderer renderer = entry.renderer;
      boolean slowCheck = now >= entry.nextSlowCheck;
      if (slowCheck) {
         boolean valid = outlineColor(mc, entity) == state.outlineColor
            && !(state instanceof LivingEntityRenderState living && living.isInvisibleToPlayer != (state.isInvisible && entity.isInvisibleTo(mc.player)))
            && (com.engineerclient.render.Visibility.INSTANCE.fullbright()
               || renderer.getPackedLightCoords(entity, partialTick) == state.lightCoords)
            && !(state instanceof LivingEntityRenderState living && living.isInWater != ((LivingEntity)entity).isInWater())
            && !(
               state instanceof AvatarRenderState avatar
                  && (avatar.isSpectator != entity.isSpectator() || !avatar.skin.equals(((ClientAvatarEntity)entity).getSkin()))
            );
         if (!valid) {
            holder.aeterna$setEntry(null);
            return null;
         }

         entry.nextSlowCheck = now + SLOW_CHECK_TICKS;
         readNameRanges(entity, entry);
      }

      boolean animTickDue = StateVerifier.active || RefreshRatePacer.shouldUpdate(entry.lastAnimUpdateNs);
      if (animTickDue) {
         entry.lastAnimUpdateNs = RefreshRatePacer.nextTimestamp(entity.getId(), entry.lastAnimUpdateNs);
         if (!entry.staticPose) {
            state.ageInTicks = entity.tickCount + partialTick;
            if (state instanceof SubmitHolder stateHolder) {
               stateHolder.aeterna$bumpPoseVersion();
            }
         }
         if (state instanceof ArmorStandRenderState stand) {
            stand.wiggle = (float)(now - ((ArmorStand)entity).lastHit) + partialTick;
         }

         if (state instanceof AvatarRenderState avatar && avatar.showCape) {
            float oldFlap = avatar.capeFlap;
            float oldLean = avatar.capeLean;
            float oldLean2 = avatar.capeLean2;
            ((AvatarRendererInvoker)renderer).aeterna$extractCapeState((Avatar)entity, avatar, partialTick);
            if ((avatar.capeFlap != oldFlap || avatar.capeLean != oldLean || avatar.capeLean2 != oldLean2) && state instanceof SubmitHolder stateHolder) {
               stateHolder.aeterna$bumpPoseVersion();
            }
         }
      }

      ModCompat.startFrame(entity, state, partialTick);
      if (dispatcher.camera != null) {
         double distanceSq = dispatcher.distanceToSqr(entity);
         if (!slowCheck && !crosses(entry.nameBuiltAtSq, distanceSq, entry.nameRangeSq) && !crosses(entry.nameBuiltAtSq, distanceSq, entry.scoreRangeSq)) {
            state.distanceToCameraSq = distanceSq;
         } else {
            ((EntityRendererInvoker)renderer).aeterna$extractNameTags(entity, state, partialTick);
            entry.nameBuiltAtSq = distanceSq;
         }

         if (animTickDue && state instanceof DisplayEntityRenderState display) {
            float xRot = dispatcher.camera.xRot();
            float yRot = dispatcher.camera.yRot();
            if (display.cameraXRot != xRot || display.cameraYRot != yRot) {
               display.cameraXRot = xRot;
               display.cameraYRot = yRot;
               if (display.renderState != null
                  && display.renderState.billboardConstraints() != BillboardConstraints.FIXED
                  && state instanceof SubmitHolder stateHolder) {
                  stateHolder.aeterna$bumpPoseVersion();
               }
            }
         }

         if (state.shadowRadius > 0.0F) {
            ((EntityRendererInvoker)renderer).aeterna$extractShadow(state, mc, level);
         }
      }

      hits++;
      if (state instanceof SubmitHolder stateHolder) {
         applyNametagVisibility(entity, state, stateHolder);
         if (entry.staticPose) {
            EntityResident resident = holder.aeterna$resident();
            if (resident != null && state.outlineColor == 0 && entity != mc.getCameraEntity()) {
               resident.nameRangeSq = entry.nameRangeSq;
               stateHolder.aeterna$setResident(resident);
            }
         }
      }
      if (StateVerifier.active) {
         StateVerifier.check(entity, state, dispatcher.extractEntity(entity, partialTick));
      }

      return state;
   }

   public static void remember(Entity entity, EntityRenderState state, float partialTick) {
      if (Aeterna.enabled && entity instanceof CacheHolder holder && isCachedType(entity)) {
         Minecraft mc = Minecraft.getInstance();
         Level level = entity.level();
         long now = level.getGameTime();
         if (!canCache(entity, state, mc, now)) {
            holder.aeterna$setEntry(null);
         } else {
            rebuilt++;
            boolean staticPose = isStaticPoseEntity(entity);
            EntityRenderer<?, ?> renderer = ((FastRendererAccess)mc.getEntityRenderDispatcher()).aeterna$fastRendererAccess(entity);
            if (staticPose
               && entity instanceof net.minecraft.world.entity.Interaction
               && state.nameTag == null
               && state.shadowRadius <= 0.0F
               && state.leashStates == null
               && state.outlineColor == 0
               && !state.displayFireAnimation) {
               EntityResident resident = holder.aeterna$resident();
               if (resident == null) {
                  resident = new EntityResident(entity);
                  holder.aeterna$setResident(resident);
               }
               resident.cachedRenderer = renderer;
               AABB box = ((EntityRendererInvoker)renderer).aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5);
               boolean affected = ((EntityRendererInvoker)renderer).aeterna$affectedByCulling(entity);
               resident.promoteToEmptyHologram(SectionPos.asLong(entity.blockPosition()), box, affected);
               return;
            }
            if (staticPose && HologramFastPath.isEligible(entity) && entity instanceof ArmorStand stand) {
               EntityResident resident = holder.aeterna$resident();
               if (resident == null) {
                  resident = new EntityResident(entity);
                  holder.aeterna$setResident(resident);
               }
               resident.cachedRenderer = renderer;
               resident.cachedGlowing = SpatialVisibilityCache.isGlowingFast(entity);
               resident.lastRawGlowing = entity.isCurrentlyGlowing();
               HologramFastPath.refreshHologramMetadata(resident, stand, renderer, partialTick, now);
               AABB box = ((EntityRendererInvoker)renderer).aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5);
               boolean affected = ((EntityRendererInvoker)renderer).aeterna$affectedByCulling(entity);
               resident.promoteToHologram(SectionPos.asLong(entity.blockPosition()), box, affected);
               return;
            }

            boolean movingPaced = Aeterna.refreshRateCap
               && !StateVerifier.active
               && (entity instanceof LocalPlayer
                  || !isStill(entity)
                  || isContinuouslyAnimatedPacedMob(entity)
                  || (entity instanceof LivingEntity living && !sameAnimationEndpoints(living)))
               && !EntityResident.isRigidCandidate(entity);
            if (state instanceof SubmitHolder stateHolder) {
               stateHolder.aeterna$setStaticPose(staticPose && !movingPaced);
               stateHolder.aeterna$setMovingPaced(movingPaced);
               stateHolder.aeterna$bumpPoseVersion();
            }
            RenderStateCache.Entry entry = new RenderStateCache.Entry(entity, state, renderer, staticPose, epoch, frameShadows, level, now);
            entry.movingPaced = movingPaced;
            if (movingPaced) {
               long nextNs = RefreshRatePacer.nextTimestamp(entity.getId(), holder.aeterna$animUpdateNs());
               entry.lastAnimUpdateNs = nextNs;
               holder.aeterna$setAnimUpdateNs(nextNs);
            } else {
               holder.aeterna$setAnimUpdateNs(0L);
            }
            holder.aeterna$setEntry(entry);
            stored++;

            if (!movingPaced && staticPose && (isStill(entity) || EntityResident.isRigidCandidate(entity)) && state.outlineColor == 0 && entity != mc.getCameraEntity()) {
               EntityResident resident = holder.aeterna$resident();
               if (resident != null) {
                  resident.cachedRenderer = renderer;
                  resident.nameRangeSq = entry.nameRangeSq;
                  resident.cachedGlowing = SpatialVisibilityCache.isGlowingFast(entity);
                  resident.lastRawGlowing = entity.isCurrentlyGlowing();
                  AABB box = ((EntityRendererInvoker)renderer).aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5);
                  boolean affected = ((EntityRendererInvoker)renderer).aeterna$affectedByCulling(entity);
                  resident.setBoundsFromBox(box, affected);
                  resident.sectionKey = SectionPos.asLong(entity.blockPosition());
                  if (resident.mode == Mode.DYNAMIC && Aeterna.gpuRetained) {
                     resident.mode = Mode.SETTLING;
                     resident.settledTick = now;
                  }
                  if (state instanceof SubmitHolder stateHolder) {
                     stateHolder.aeterna$setResident(resident);
                  }
               }
            }
         }
      }
   }

   private static void applyNametagVisibility(Entity entity, EntityRenderState state, SubmitHolder stateHolder) {
      int vis = state.nameTag == null || state.outlineColor != 0
         ? io.github.aeterna.culling.NameTagVisibility.NAMETAG_VISIBLE
         : io.github.aeterna.culling.NameTagVisibility.nametagState(
            entity,
            state.nameTag,
            Aeterna.alwaysShowStarredThroughWalls && io.github.aeterna.culling.NameTagVisibility.isStarredEntity(entity, state.nameTag)
         );
      stateHolder.aeterna$setNametagVisible(vis != io.github.aeterna.culling.NameTagVisibility.NAMETAG_HIDDEN);
      boolean partial = vis == io.github.aeterna.culling.NameTagVisibility.NAMETAG_PARTIAL;
      stateHolder.aeterna$setNametagPartial(partial);
      state.isDiscrete = partial || stateHolder.aeterna$baseIsDiscrete();
   }

   private static void readNameRanges(Entity entity, RenderStateCache.Entry entry) {
      double name = 64.0;
      double score = 10.0;
      if (entity instanceof LivingEntity living) {
         name = living.getAttributeValue(Attributes.NAME_TAG_DISTANCE);
         score = living.getAttributeValue(Attributes.BELOW_NAME_DISTANCE);
      }

      entry.nameRangeSq = name * name;
      entry.scoreRangeSq = score * score;
   }

   private static boolean crosses(double fromSq, double toSq, double rangeSq) {
      return fromSq < rangeSq != toSq < rangeSq;
   }

   private static boolean isCachedType(Entity entity) {
      return (!(entity instanceof LocalPlayer) || (Aeterna.refreshRateCap && frameFirstPerson))
         && (!(entity instanceof Bat || entity instanceof Squid) || (Aeterna.refreshRateCap && !StateVerifier.active))
         && !(entity instanceof EndCrystal)
         && !(entity instanceof EnderDragon);
   }

   private static boolean isStaticPoseEntity(Entity entity) {
      return !(entity instanceof ItemEntity)
         && !(entity instanceof ExperienceOrb)
         && !(entity instanceof Bat)
         && !(entity instanceof Squid)
         && !(entity instanceof WitherBoss)
         && !(entity instanceof Blaze)
         && !(entity instanceof Guardian)
         && !(entity instanceof Phantom)
         && !(entity instanceof Ghast)
         && !(entity instanceof Breeze)
         && !(entity instanceof Allay)
         && !(entity instanceof Vex);
   }

   // Bat/Squid/Blaze/WitherBoss/Phantom/Ghast/Breeze/Allay/Vex animate even at rest -> always movingPaced (pos lerp/frame, anim at monitor Hz), never static cache/GPU residency. Guardians excluded (laser).
   public static boolean isContinuouslyAnimatedPaced(
      boolean refreshRateCap, boolean verifierActive, boolean isLiving, boolean isStaticPose, boolean isGuardian
   ) {
      return refreshRateCap && !verifierActive && isLiving && !isStaticPose && !isGuardian;
   }

   private static boolean isContinuouslyAnimatedPacedMob(Entity entity) {
      return isContinuouslyAnimatedPaced(
         Aeterna.refreshRateCap,
         StateVerifier.active,
         entity instanceof LivingEntity,
         isStaticPoseEntity(entity),
         entity instanceof Guardian
      );
   }

   private static void fillAnimation(LivingEntity entity, float partialTick, float[] out) {
      out[0] = entity.walkAnimation.position(partialTick);
      out[1] = entity.walkAnimation.speed(partialTick);
      out[2] = entity.getSwimAmount(partialTick);
      out[3] = entity.elytraAnimationState.getRotX(partialTick);
      out[4] = entity.elytraAnimationState.getRotY(partialTick);
      out[5] = entity.elytraAnimationState.getRotZ(partialTick);
   }

   private static boolean isZeroAnimation(LivingEntity entity, float partialTick) {
      return entity.walkAnimation.position(partialTick) == 0.0F
         && entity.walkAnimation.speed(partialTick) == 0.0F
         && entity.getSwimAmount(partialTick) == 0.0F
         && entity.elytraAnimationState.getRotX(partialTick) == 0.0F
         && entity.elytraAnimationState.getRotY(partialTick) == 0.0F
         && entity.elytraAnimationState.getRotZ(partialTick) == 0.0F;
   }

   private static boolean matchesAnimation(float[] anim, LivingEntity entity, float partialTick) {
      return anim[0] == entity.walkAnimation.position(partialTick)
         && anim[1] == entity.walkAnimation.speed(partialTick)
         && anim[2] == entity.getSwimAmount(partialTick)
         && anim[3] == entity.elytraAnimationState.getRotX(partialTick)
         && anim[4] == entity.elytraAnimationState.getRotY(partialTick)
         && anim[5] == entity.elytraAnimationState.getRotZ(partialTick);
   }

   private static boolean sameAnimationEndpoints(LivingEntity living) {
      fillAnimation(living, 0.0F, ANIM_A);
      fillAnimation(living, 1.0F, ANIM_B);
      for (int i = 0; i < ANIMATION_VALUES; i++) {
         if (ANIM_A[i] != ANIM_B[i]) {
            return false;
         }
      }

      return true;
   }

   private static boolean canCache(Entity entity, EntityRenderState state, Minecraft mc, long now) {
      if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) {
         return false;
      }

      boolean localFirstPerson = entity instanceof LocalPlayer && frameFirstPerson;
      boolean rigidMoving = EntityResident.isRigidCandidate(entity) && entity.getXRot() == entity.xRotO;
      boolean moving = !isStill(entity) || (entity instanceof LivingEntity living && !sameAnimationEndpoints(living));
      boolean continuousPaced = isContinuouslyAnimatedPacedMob(entity);
      boolean allowMovingPaced = (moving || localFirstPerson || continuousPaced)
         && Aeterna.refreshRateCap
         && !StateVerifier.active
         && entity instanceof LivingEntity
         && (isStaticPoseEntity(entity) || continuousPaced)
         && !(entity instanceof ArmorStand);
      if (entity.getVehicle() instanceof LivingEntity
         || entity.isVehicle()
         || (!isStill(entity) && !rigidMoving && !allowMovingPaced)
         || (!allowMovingPaced && !isSettled(entity, mc, mc.getEntityRenderDispatcher(), now))
         || (allowMovingPaced && (entity == mc.getEntityRenderDispatcher().crosshairPickEntity
            || (entity == mc.getCameraEntity() && !localFirstPerson)
            || entity.isRemoved()))) {
         return false;
      }

      if (!allowMovingPaced && entity instanceof LivingEntity living && !sameAnimationEndpoints(living)) {
         return false;
      }

      return switch (entity) {
         case ItemFrame frame -> ModCompat.shouldRetainItemFrames()
            && state instanceof ItemFrameRenderState frameState
            && frameState.mapId == null
            && isSteady(frame.getItem(), mc);
         case ItemDisplay display -> display.itemRenderState() == null || isSteady(display.itemRenderState().itemStack(), mc);
         case ItemEntity item -> isSteady(item.getItem(), mc);
         case LivingEntity living -> isSteady(living.getMainHandItem(), mc)
            && isSteady(living.getOffhandItem(), mc)
            && isSteady(living.getItemBySlot(EquipmentSlot.HEAD), mc);
         default -> true;
      };
   }

   private static boolean isStill(Entity entity) {
      if (entity.getX() != entity.xOld
         || entity.getY() != entity.yOld
         || entity.getZ() != entity.zOld
         || entity.getYRot() != entity.yRotO
         || entity.getXRot() != entity.xRotO) {
         return false;
      }

      return !(entity instanceof LivingEntity living) || (living.yBodyRot == living.yBodyRotO && living.yHeadRot == living.yHeadRotO);
   }

   private static boolean sameYaw(Entity entity, RenderStateCache.Entry entry) {
      if (entity.getYRot() != entry.yRot) {
         return false;
      }
      if (entity instanceof LivingEntity living) {
         return living.yBodyRot == entry.bodyRot
            && living.yBodyRot == living.yBodyRotO
            && living.yHeadRot == entry.headRot
            && living.yHeadRot == living.yHeadRotO;
      }
      return entity.getYRot() == entity.yRotO;
   }

   private static boolean isAt(Entity entity, RenderStateCache.Entry entry) {
      if (!isStill(entity)
         || entity.getX() != entry.x
         || entity.getY() != entry.y
         || entity.getZ() != entry.z
         || entity.getYRot() != entry.yRot
         || entity.getXRot() != entry.xRot) {
         return false;
      }

      return !(entity instanceof LivingEntity living) || (living.yBodyRot == entry.bodyRot && living.yHeadRot == entry.headRot);
   }

   private static boolean isSettled(Entity entity, Minecraft mc, EntityRenderDispatcher dispatcher, long now) {
      if (entity == dispatcher.crosshairPickEntity || entity == mc.getCameraEntity() || entity.isRemoved()) {
         return false;
      }

      if (entity instanceof ArmorStand stand) {
         return stand.hurtTime <= 0 && stand.deathTime <= 0 && now - stand.lastHit >= 5L;
      }

      if (entity instanceof LivingEntity living
         && (
            living.hurtTime > 0
               || living.deathTime > 0
               || living.getFallFlyingTicks() > 0
               || living.isSwinging()
               || living.getTicksSinceLastKineticHitFeedback(0.0F) != 0.0F
               || living.isUsingItem()
               || living.getSwingAnimation(0.0F) != 0.0F
               || living.getSwingAnimation(1.0F) != 0.0F
         )) {
         return false;
      }

      return !(
         entity instanceof Display display
            && (!(display.calculateInterpolationProgress(0.0F) >= 1.0F) || ((DisplayAccessor)display).aeterna$updatePending())
      );
   }

   private static boolean isSteady(ItemStack stack, Minecraft mc) {
      if (stack.isEmpty()) {
         return true;
      }

      if (!stack.is(Items.CLOCK) && !stack.is(Items.COMPASS) && !stack.is(Items.RECOVERY_COMPASS)) {
         ResolvableProfile profile = com.engineerclient.render.PackDisabler.profile(stack, stack.get(DataComponents.PROFILE));
         return profile == null || mc.playerSkinRenderCache().lookup(profile).isDone();
      } else {
         return false;
      }
   }

   private static int outlineColor(Minecraft mc, Entity entity) {
      return mc.shouldEntityAppearGlowing(entity) ? ARGB.opaque(entity.getTeamColor()) : 0;
   }

   public static final class Entry {
      final EntityRenderState state;
      final EntityRenderer<?, ?> renderer;
      final boolean staticPose;
      final int epoch;
      final boolean shadows;
      final Level level;
      double x;
      double y;
      double z;
      final float yRot;
      final float xRot;
      final float bodyRot;
      final float headRot;
      final @Nullable Entity vehicle;
      final float @Nullable [] animation;
      final long expires;
      long nextSlowCheck;
      long lastAnimUpdateNs;
      boolean movingPaced;
      double nameRangeSq;
      double scoreRangeSq;
      double nameBuiltAtSq;

      Entry(Entity entity, EntityRenderState state, EntityRenderer<?, ?> renderer, boolean staticPose, int epoch, boolean shadows, Level level, long now) {
         this.state = state;
         this.renderer = renderer;
         this.staticPose = staticPose;
         this.epoch = epoch;
         this.shadows = shadows;
         this.level = level;
         this.x = entity.getX();
         this.y = entity.getY();
         this.z = entity.getZ();
         this.yRot = entity.getYRot();
         this.xRot = entity.getXRot();
         this.bodyRot = entity instanceof LivingEntity living ? living.yBodyRot : 0.0F;
         this.headRot = entity instanceof LivingEntity living ? living.yHeadRot : 0.0F;
         this.vehicle = entity.getVehicle();
         if (entity instanceof LivingEntity living && !RenderStateCache.isZeroAnimation(living, 1.0F)) {
            float[] anim = new float[ANIMATION_VALUES];
            RenderStateCache.fillAnimation(living, 1.0F, anim);
            this.animation = anim;
         } else {
            this.animation = null;
         }

         int id = entity.getId();
         this.nextSlowCheck = now + 1L + Math.floorMod(id, 5);
         this.expires = now + 1200L + Math.floorMod(id, 200);
         this.nameBuiltAtSq = state.distanceToCameraSq;
         RenderStateCache.readNameRanges(entity, this);
      }
   }
}
