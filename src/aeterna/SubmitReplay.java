package io.github.aeterna;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import io.github.aeterna.gpu.GpuPassPhase;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.RegionDrawSlice;
import io.github.aeterna.gpu.RenderTypePrepareAccess;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager.RigidMesh;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.skull.SkullModelBase.State;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState.LeashState;
import net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Display.BillboardConstraints;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

public final class SubmitReplay {
   private static final float POSITION_TOLERANCE = 1.0E-4F;
   private static final int[] EMPTY_INTS = new int[0];
   public static long replayed;
   public static long built;
   private static int frame;
   private static final boolean DEBUG = Boolean.getBoolean("aeterna.debugSubmit");
   private static final Map<String, Integer> reasons = new TreeMap<>();
   private static final PoseStack replayPose = new PoseStack();
   private static final SubmitReplay.Recorder REUSABLE_RECORDER = new SubmitReplay.Recorder();
   private static SubmitReplay.@Nullable Recorder current;
   private static SubmitReplay.@Nullable Record activeRecord;
   // one entry per open beginRecord (nested entity submits): the outer submit's state, restored by its endRecord
   private static final OuterStack OUTER = new OuterStack();

   static final class OuterStack {
      private @Nullable Object[] records = new Object[4];
      private @Nullable Object[] recorders = new Object[4];
      int depth;

      void push(@Nullable Object record, @Nullable Object recorder) {
         if (this.depth == this.records.length) {
            this.records = Arrays.copyOf(this.records, this.depth * 2);
            this.recorders = Arrays.copyOf(this.recorders, this.depth * 2);
         }
         this.records[this.depth] = record;
         this.recorders[this.depth] = recorder;
         this.depth++;
      }

      // false = unbalanced endRecord (nothing to restore)
      boolean pop() {
         if (this.depth == 0) {
            return false;
         }
         this.depth--;
         return true;
      }

      @Nullable Object record() {
         return this.records[this.depth];
      }

      @Nullable Object recorder() {
         return this.recorders[this.depth];
      }

      void clearTop() {
         this.records[this.depth] = null;
         this.recorders[this.depth] = null;
      }

      boolean holdsRecorder(Object recorder) {
         for (int i = 0; i < this.depth; i++) {
            if (this.recorders[i] == recorder) {
               return true;
            }
         }
         return false;
      }
   }

   private SubmitReplay() {
   }

   public static void newFrame() {
      frame++;
      if (DEBUG && frame % 600 == 0 && !reasons.isEmpty()) {
         Aeterna.LOG.info("Submit replay: {} replayed, {} run; why run: {}", replayed, built, reasons);
         reasons.clear();
      }
   }

   private static void debug(String reason) {
      if (DEBUG) {
         reasons.merge(reason, 1, Integer::sum);
      }
   }

   private static String difference(CallList a, CallList b, float dx, float dy, float dz) {
      if (a.size() != b.size()) {
         return "count " + a.size() + " -> " + b.size();
      }

      for (int i = 0; i < a.size(); i++) {
         SubmitReplay.Call p = a.get(i);
         SubmitReplay.Call q = b.get(i);
         if (!p.sameAs(q, dx, dy, dz)) {
            String field = p.kind != q.kind
               ? "kind"
               : (
                  p.order != q.order
                     ? "order"
                     : (
                        p.model != q.model
                           ? "model"
                           : (
                              !SubmitReplay.Call.sameState(p.state, q.state)
                                 ? "state " + (p.state == null ? "null" : p.state.getClass().getSimpleName())
                                 : (
                                    p.part != q.part
                                       ? "part"
                                       : (
                                          p.renderType != q.renderType
                                             ? "renderType"
                                             : (
                                                p.uvMapping != q.uvMapping
                                                   ? "uvMapping"
                                                   : (
                                                      p.light != q.light
                                                         ? "light"
                                                         : (
                                                            p.overlay != q.overlay
                                                               ? "overlay"
                                                               : (
                                                                  p.tint != q.tint
                                                                     ? "tint"
                                                                     : (
                                                                        p.outline != q.outline
                                                                           ? "outline"
                                                                           : (
                                                                              p.displayContext != q.displayContext
                                                                                 ? "context"
                                                                                 : (
                                                                                    !Arrays.equals(p.tintLayers, q.tintLayers)
                                                                                       ? "tints"
                                                                                       : (
                                                                                          !Objects.equals(p.quads, q.quads)
                                                                                             ? "quads"
                                                                                             : (p.foilType != q.foilType ? "foil" : "pose")
                                                                                       )
                                                                                 )
                                                                           )
                                                                     )
                                                               )
                                                         )
                                                   )
                                             )
                                       )
                                 )
                           )
                     )
               );
            return p.kind + " " + field;
         }
      }

      return "?";
   }

   public static boolean tryReplay(
      EntityRenderer<?, ?> renderer,
      EntityRenderState state,
      PoseStack poseStack,
      SubmitNodeCollector collector,
      CameraRenderState camera
   ) {
      if (!Aeterna.enabled || !Aeterna.submitReplay || !(state instanceof SubmitHolder holder) || !holder.aeterna$submitStatic()) {
         return false;
      }

      SubmitReplay.Record record = holder.aeterna$submitRecord();
      int poseVersion = holder.aeterna$poseVersion();
      if (record == null || record.lastFrame != frame - 1 || record.poseVersion != poseVersion || record.status != VertexReplay.Status.READY || StateVerifier.active) {
         return false;
      }
      if (RenderStateCache.replayShadowDue(state)) {
         // replay shadow: submitted the vanilla way into the recorder; endRecord compares it with this record
         LiveStateStats.replayShadowFrames++;
         return false;
      }

      Matrix4f base = poseStack.last().pose();
      if (!sameLinear(record.baseLinear, base)) {
         return false;
      }

      record.lastFrame = frame;
      float dx = base.m30() - record.baseX;
      float dy = base.m31() - record.baseY;
      float dz = base.m32() - record.baseZ;
      replay(renderer, state, record, poseStack, collector, camera, dx, dy, dz);
      replayed++;
      // GPU residency of entity states is dormant: live states never carry a resident (FreshStateMark.markRefreshed clears it),
      // because a GPU-resident entity would skip the per-frame extract the replay gate needs. Needs a per-frame validated GPU draw.
      if (Aeterna.gpuRetained) {
         EntityResident resident = holder.aeterna$resident();
         if (resident != null && resident.mode == Mode.SETTLING) {
            tryPromoteToGpu(resident, state, record);
         }
      }
      return true;
   }

   private static final long LIVING_SETTLE_TICKS = 10L;

   private static void tryPromoteToGpu(EntityResident resident, EntityRenderState state, Record record) {
      CallList calls = record.calls;
      if (calls == null || calls.isEmpty()) {
         if (calls != null
            && resident.entity instanceof net.minecraft.world.entity.Interaction
            && state.nameTag == null
            && state.shadowRadius <= 0.0F
            && state.leashStates == null
            && state.outlineColor == 0
            && !state.displayFireAnimation) {
            long secKey = SectionPos.asLong(resident.entity.blockPosition());
            resident.promoteToEmptyHologram(
               secKey,
               new net.minecraft.world.phys.AABB(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ),
               resident.affectedByCulling
            );
         }
         return;
      }
      if (resident.entity instanceof net.minecraft.world.entity.LivingEntity
         && !(resident.entity instanceof net.minecraft.world.entity.decoration.ArmorStand)) {
         long now = resident.entity.level().getGameTime();
         if (resident.settledTick < 0L) {
            resident.settledTick = now;
            return;
         }
         if (now - resident.settledTick < LIVING_SETTLE_TICKS) {
            return;
         }
      }
      if (state.outlineColor != 0
         || state.leashStates != null
         || state.passengerOffset != null
         || state.displayFireAnimation
         || io.github.aeterna.culling.SpatialVisibilityCache.isDisplayFireFast(resident.entity)
         || (state instanceof AvatarRenderState avatar && avatar.scoreText != null)
         || (state instanceof DisplayEntityRenderState display
            && (display.renderState == null || display.renderState.billboardConstraints() != BillboardConstraints.FIXED))) {
         if (state.outlineColor != 0) {
            Diagnostics.noteGpuReject("outlineColor");
         } else if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) {
            Diagnostics.noteGpuReject("leashOrPassengerOrFire");
         } else if (state instanceof AvatarRenderState) {
            Diagnostics.noteGpuReject("avatarScoreText");
         } else {
            Diagnostics.noteGpuReject("nonFixedDisplay");
         }
         resident.mode = Mode.RETAINED_ANIMATED;
         return;
      }

      boolean useOit = Minecraft.getInstance().gameRenderer.useImprovedTransparency();
      boolean rigidInstance = EntityResident.isRigidCandidate(resident.entity);
      float captureYaw = rigidInstance
         ? (resident.entity instanceof net.minecraft.world.entity.LivingEntity living ? living.yBodyRot : resident.entity.getYRot())
         : 0.0F;
      float captureHeadDelta = rigidInstance && resident.entity instanceof net.minecraft.world.entity.LivingEntity living
         ? living.yHeadRot - living.yBodyRot
         : 0.0F;
      float captureXRot = rigidInstance ? resident.entity.getXRot() : 0.0F;
      long secKey = SectionPos.asLong(resident.entity.blockPosition());
      int originX = SectionPos.sectionToBlockCoord(SectionPos.x(secKey));
      int originY = SectionPos.sectionToBlockCoord(SectionPos.y(secKey));
      int originZ = SectionPos.sectionToBlockCoord(SectionPos.z(secKey));
      double entityX = state.x;
      double entityY = state.y;
      double entityZ = state.z;

      List<RegionDrawSlice> slices = new ArrayList<>(calls.size());
      for (int i = 0, n = calls.size(); i < n; i++) {
         Call call = calls.get(i);
         if (call.kind == Kind.NAME_DISPLAY) {
            continue;
         }
         if (call.kind == Kind.TEXT || call.kind == Kind.TEXT_BACKGROUND) {
            Diagnostics.noteGpuReject("textSubmit");
            resident.mode = Mode.RETAINED_ANIMATED;
            return;
         }
         if (call.kind == Kind.ITEM && call.foilType == FoilType.SPECIAL) {
            Diagnostics.noteGpuReject("specialFoilItem");
            resident.mode = Mode.RETAINED_ANIMATED;
            return;
         }
         if (call.uvMapping != null || call.outline != 0) {
            Diagnostics.noteGpuReject(call.uvMapping != null ? "uvMapping" : "callOutline");
            resident.mode = Mode.RETAINED_ANIMATED;
            return;
         }
         if (VertexReplay.isAnimatedHint(call.hint)) {
            Diagnostics.noteGpuReject("animatedHint:" + call.kind);
            resident.mode = Mode.RETAINED_ANIMATED;
            return;
         }
         List<VertexReplay.ReadySnapshot> snapshots = VertexReplay.readySnapshots(
            call.hint, call.pose.pose(), record.camX, record.camY, record.camZ
         );
         if (snapshots == null) {
            if (++resident.settleFailures > 6) {
               Diagnostics.noteGpuReject("settleTimeout:" + call.kind);
               resident.mode = Mode.RETAINED_ANIMATED;
            }
            return;
         }
         for (int s = 0, sn = snapshots.size(); s < sn; s++) {
            VertexReplay.ReadySnapshot snap = snapshots.get(s);
            if (VertexReplay.positionOffset(snap.format()) < 0) {
               Diagnostics.noteGpuReject("noPositionElement");
               resident.mode = Mode.RETAINED_ANIMATED;
               return;
            }
            GpuPassPhase phase = GpuPassPhase.classify(snap.renderType(), useOit);
            if (phase == null) {
               Diagnostics.noteGpuReject("phaseNull:" + ((RenderTypePrepareAccess)(Object)snap.renderType()).aeterna$name());
               resident.mode = Mode.RETAINED_ANIMATED;
               return;
            }
            byte[] localBytes = rigidInstance
               ? RigidGpuBatchManager.toEntityLocal(
                  snap.data(),
                  snap.format(),
                  snap.vertexCount(),
                  snap.camX(),
                  snap.camY(),
                  snap.camZ(),
                  entityX,
                  entityY,
                  entityZ
               )
               : GpuRegionBatchManager.toRegionLocal(
                  snap.data(),
                  snap.format(),
                  snap.vertexCount(),
                  snap.camX(),
                  snap.camY(),
                  snap.camZ(),
                  originX,
                  originY,
                  originZ
               );
            slices.add(new RegionDrawSlice(phase, snap.renderType(), snap.renderType().primitiveTopology(), snap.format(), snap.vertexCount(), localBytes));
         }
      }

      if (slices.isEmpty()) {
         return;
      }

      resident.hasNameTag = state.nameTag != null;
      resident.cachedNameTag = state.nameTag;
      resident.cachedNameAttachment = state.nameTagAttachment;
      resident.cachedLightCoords = state.lightCoords;
      resident.cachedDiscrete = state.isDiscrete;
      resident.dirtyName = false;
      resident.hasShadow = state.shadowRadius > 0.0F && !state.shadowPieces.isEmpty();
      resident.cachedShadowRadius = state.shadowRadius;
      resident.cachedShadows = resident.hasShadow ? List.copyOf(state.shadowPieces) : Collections.emptyList();
      resident.legacyEntry = null;
      net.minecraft.world.phys.AABB cullBox = new net.minecraft.world.phys.AABB(
         resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ
      );
      if (rigidInstance) {
         RigidMesh mesh = RigidGpuBatchManager.acquireMesh(slices);
         if (mesh == null) {
            return;
         }
         resident.promoteToRigidInstanceGpu(
            mesh, cullBox, resident.affectedByCulling, entityX, entityY, entityZ, captureYaw, captureHeadDelta, captureXRot, false
         );
         return;
      }
      resident.promoteToRetainedGpu(secKey, slices, cullBox, resident.affectedByCulling);
   }

   /** Every beginRecord must be paired with exactly one endRecord, whatever it returned. */
   public static SubmitNodeCollector beginRecord(EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
      OUTER.push(activeRecord, current);
      activeRecord = null;
      current = null;
      if (!Aeterna.enabled || !Aeterna.submitReplay || !(state instanceof SubmitHolder holder) || !holder.aeterna$submitStatic()) {
         return collector;
      }

      Matrix4f base = poseStack.last().pose();
      int poseVersion = holder.aeterna$poseVersion();
      SubmitReplay.Record record = holder.aeterna$submitRecord();
      if (record == null || record.lastFrame < frame - 1 || record.poseVersion != poseVersion) {
         debug(record == null ? "new state" : "not drawn last frame");
         if (record == null) {
            record = new SubmitReplay.Record(poseVersion);
            holder.aeterna$setSubmitRecord(record);
         } else {
            record.reset(poseVersion);
         }
      } else if (!sameLinear(record.baseLinear, base)) {
         return collector;
      }

      if (record.lastFrame == frame) {
         return collector;
      }

      record.lastFrame = frame;
      built++;
      if (record.status == VertexReplay.Status.ANIMATED) {
         debug("animated");
         return collector;
      }

      activeRecord = record;
      SubmitReplay.Recorder recorder = OUTER.holdsRecorder(REUSABLE_RECORDER) ? new SubmitReplay.Recorder() : REUSABLE_RECORDER;
      recorder.reset(collector, record.recordTarget(frame));
      current = recorder;
      return recorder;
   }


   public static void endRecord(EntityRenderState state, PoseStack poseStack) {
      SubmitReplay.Record record = activeRecord;
      SubmitReplay.Recorder recorder = current;
      if (OUTER.pop()) {
         activeRecord = (SubmitReplay.Record)OUTER.record();
         current = (SubmitReplay.Recorder)OUTER.recorder();
         OUTER.clearTop();
      } else {
         activeRecord = null;
         current = null;
      }
      if (record == null || recorder == null) {
         return;
      }
      Matrix4f m = poseStack.last().pose();
      float[] l = record.baseLinear;
      l[0] = m.m00();
      l[1] = m.m01();
      l[2] = m.m02();
      l[3] = m.m10();
      l[4] = m.m11();
      l[5] = m.m12();
      l[6] = m.m20();
      l[7] = m.m21();
      l[8] = m.m22();

      float x = m.m30();
      float y = m.m31();
      float z = m.m32();
      if (recorder.unsupported) {
         Diagnostics.noteUnsupportedSubmit(recorder.why == null ? "unknown" : recorder.why);
         debug("unsupported " + recorder.why);
         record.status = VertexReplay.Status.ANIMATED;
         record.calls = null;
         record.counters = null;
         recorder.calls = null;
         return;
      }

      float dx = x - record.baseX;
      float dy = y - record.baseY;
      float dz = z - record.baseZ;
      CallList was = record.calls;
      CallList calls = recorder.calls;
      recorder.calls = null;
      boolean same = was != null && sameCalls(was, calls, dx, dy, dz);
      if (record.status == VertexReplay.Status.READY && !same && was != null) {
         // same pose version = the replay gate said "state unchanged", yet vanilla submitted something else: a key miss
         LiveStateStats.replayShadowMismatches++;
         if (LiveStateStats.replayShadowMismatches <= 20L || Long.bitCount(LiveStateStats.replayShadowMismatches) == 1) {
            Aeterna.LOG.warn("[ReplayGate][ShadowMismatch] state={} diff={} total={}", state.getClass().getSimpleName(),
               difference(was, calls, dx, dy, dz), LiveStateStats.replayShadowMismatches);
         }
      }
      if (record.status == VertexReplay.Status.READY) {
         StateVerifier.checkVertices(
            "replayed submits",
            same,
            () -> "armor stand " + (was == null ? "-" : was.size() + " " + was) + " -> " + calls.size() + " " + calls
         );
      }

      if (DEBUG) {
         debug(record.status + (same ? " same" : (was == null ? " first" : " differs: " + difference(was, calls, dx, dy, dz))));
      }

      VertexReplay.Status nextStatus = same
         ? VertexReplay.Status.READY
         : (record.status == VertexReplay.Status.SEEN ? VertexReplay.Status.CHECKING : VertexReplay.Status.ANIMATED);
      record.status = nextStatus;
      if (nextStatus == VertexReplay.Status.ANIMATED) {
         record.calls = null;
         record.counters = null;
      } else {
         record.calls = calls;
         record.counters = ModCompat.readCounters(state);
         record.baseX = x;
         record.baseY = y;
         record.baseZ = z;
         record.camX = io.github.aeterna.culling.SpatialVisibilityCache.camX();
         record.camY = io.github.aeterna.culling.SpatialVisibilityCache.camY();
         record.camZ = io.github.aeterna.culling.SpatialVisibilityCache.camZ();
      }
   }

   private static void replay(
      EntityRenderer<?, ?> renderer,
      EntityRenderState state,
      SubmitReplay.Record record,
      PoseStack poseStack,
      SubmitNodeCollector collector,
      CameraRenderState camera,
      float dx,
      float dy,
      float dz
   ) {
      CallList calls = Objects.requireNonNull(record.calls);
      calls.usedFrame = frame;
      int lastOrder = Integer.MIN_VALUE;
      OrderedSubmitNodeCollector lastTarget = collector;
      for (int i = 0, n = calls.size(); i < n; i++) {
         SubmitReplay.Call call = calls.get(i);
         if (call.kind == SubmitReplay.Kind.NAME_DISPLAY) {
            poseStack.pushPose();
            setShifted(poseStack.last(), call.pose, dx, dy, dz);
            ((EntityRendererInvoker)renderer).aeterna$submitNameDisplay(state, poseStack, collector, camera);
            poseStack.popPose();
         } else {
            PoseStack pose = replayPose;
            setShifted(pose.last(), call.pose, dx, dy, dz);
            OrderedSubmitNodeCollector target;
            if (call.order < 0) {
               target = collector;
            } else {
               if (call.order != lastOrder) {
                  lastOrder = call.order;
                  lastTarget = collector.order(call.order);
               }
               target = lastTarget;
            }
            replayCall(target, call, pose);
         }
      }

      ModCompat.writeCounters(state, record.counters);
   }

   private static void replayCall(OrderedSubmitNodeCollector target, SubmitReplay.Call call, PoseStack pose) {
      if (call.hint == null) {
         call.hint = call.freshHint();
      }

      VertexReplay.pending = call.hint;
      try {
         replayCallWith(target, call, pose);
      } finally {
         VertexReplay.pending = null;
      }
   }

   private static void replayCallWith(OrderedSubmitNodeCollector target, SubmitReplay.Call call, PoseStack pose) {
      switch (call.kind) {
         case MODEL -> target.submitModel(call.model, call.state, pose, call.renderType, call.light, call.overlay, call.tint, call.uvMapping, call.outline);
         case MODEL_PART -> target.submitModelPart(call.part, pose, call.renderType, call.light, call.overlay, call.uvMapping, call.tint, call.outline);
         case ITEM -> target.submitItem(pose, call.displayContext, call.light, call.overlay, call.outline, call.tintLayers, call.quads, call.foilType);
         case BLOCK_MODEL -> target.submitBlockModel(pose, call.renderType, call.blockParts, call.tintLayers, call.light, call.overlay, call.outline);
         case TEXT -> target.submitText(
            pose,
            call.textX,
            call.textY,
            call.formattedText,
            call.dropShadow,
            call.displayMode,
            call.light,
            call.textColor,
            call.backgroundColor,
            call.outline
         );
         case TEXT_BACKGROUND -> target.submitTextBackground(
            pose, call.textX, call.textY, call.textX1, call.textY1, call.textColor, call.displayMode, call.light
         );
         default -> throw new IllegalStateException();
      }
   }

   private static void setShifted(Pose target, Pose source, float dx, float dy, float dz) {
      target.set(source);
      if (dx != 0.0F || dy != 0.0F || dz != 0.0F) {
         Matrix4f m = target.pose();
         m.m30(m.m30() + dx);
         m.m31(m.m31() + dy);
         m.m32(m.m32() + dz);
      }
   }

   private static boolean sameCalls(CallList a, CallList b, float dx, float dy, float dz) {
      int n = a.size();
      if (n != b.size()) {
         return false;
      }

      for (int i = 0; i < n; i++) {
         if (!a.get(i).sameAs(b.get(i), dx, dy, dz)) {
            return false;
         }
      }

      return true;
   }

   private static boolean sameLinear(float[] l, Matrix4f m) {
      return l[0] == m.m00()
         && l[1] == m.m01()
         && l[2] == m.m02()
         && l[3] == m.m10()
         && l[4] == m.m11()
         && l[5] == m.m12()
         && l[6] == m.m20()
         && l[7] == m.m21()
         && l[8] == m.m22();
   }

   private static boolean samePose(Pose a, Pose b, float dx, float dy, float dz) {
      Matrix4f p = a.pose();
      Matrix4f q = b.pose();
      Matrix3f n = a.normal();
      Matrix3f o = b.normal();
      return p.m00() == q.m00()
         && p.m01() == q.m01()
         && p.m02() == q.m02()
         && p.m03() == q.m03()
         && p.m10() == q.m10()
         && p.m11() == q.m11()
         && p.m12() == q.m12()
         && p.m13() == q.m13()
         && p.m20() == q.m20()
         && p.m21() == q.m21()
         && p.m22() == q.m22()
         && p.m23() == q.m23()
         && p.m33() == q.m33()
         && Math.abs(p.m30() + dx - q.m30()) <= POSITION_TOLERANCE
         && Math.abs(p.m31() + dy - q.m31()) <= POSITION_TOLERANCE
         && Math.abs(p.m32() + dz - q.m32()) <= POSITION_TOLERANCE
         && n.m00 == o.m00
         && n.m01 == o.m01
         && n.m02 == o.m02
         && n.m10 == o.m10
         && n.m11 == o.m11
         && n.m12 == o.m12
         && n.m20 == o.m20
         && n.m21 == o.m21
         && n.m22 == o.m22;
   }

   public static SubmitNodeCollector redirectNameDisplay(SubmitNodeCollector collector, PoseStack poseStack) {
      SubmitReplay.Recorder recorder = current;
      if (recorder != null && collector == recorder) {
         recorder.calls.add(SubmitReplay.Kind.NAME_DISPLAY, -1, poseStack);
         return Objects.requireNonNull(recorder.root);
      }

      return collector;
   }

   // Owned by a Record's call buffer and reused by every recording into that buffer: pose, hint and tint array included.
   private static final class Call {
      SubmitReplay.Kind kind;
      int order;
      final Pose pose = new Pose();
      @Nullable Model model;
      @Nullable Object state;
      @Nullable ModelPart part;
      @Nullable RenderType renderType;
      @Nullable UvMapping uvMapping;
      int light;
      int overlay;
      int tint;
      int outline;
      @Nullable ItemDisplayContext displayContext;
      int @Nullable [] tintLayers;
      @Nullable ItemQuads quads;
      @Nullable FoilType foilType;
      @Nullable List<BlockStateModelPart> blockParts;
      float textX;
      float textY;
      float textX1;
      float textY1;
      @Nullable FormattedCharSequence formattedText;
      boolean dropShadow;
      @Nullable DisplayMode displayMode;
      int textColor;
      int backgroundColor;
      VertexReplay.@Nullable Hint hint;
      private VertexReplay.@Nullable Hint spareHint;
      private int @Nullable [] spareTints;

      Call(SubmitReplay.Kind kind, int order, Pose pose) {
         this.reset(kind, order, pose);
      }

      // equal to a freshly constructed call; the hint and tint array are kept aside for reuse
      void reset(SubmitReplay.Kind kind, int order, Pose pose) {
         this.kind = kind;
         this.order = order;
         this.pose.set(pose);
         this.model = null;
         this.state = null;
         this.part = null;
         this.renderType = null;
         this.uvMapping = null;
         this.light = 0;
         this.overlay = 0;
         this.tint = 0;
         this.outline = 0;
         this.displayContext = null;
         if (this.tintLayers != null && this.tintLayers.length != 0) {
            this.spareTints = this.tintLayers;
         }
         this.tintLayers = null;
         this.quads = null;
         this.foilType = null;
         this.blockParts = null;
         this.textX = 0.0F;
         this.textY = 0.0F;
         this.textX1 = 0.0F;
         this.textY1 = 0.0F;
         this.formattedText = null;
         this.dropShadow = false;
         this.displayMode = null;
         this.textColor = 0;
         this.backgroundColor = 0;
         if (this.hint != null) {
            this.spareHint = this.hint;
         }
         this.hint = null;
      }

      // A tint array handed to vanilla (submits, vertex replay keys) is never written again: equal contents reuse it, others copy.
      void setTints(int[] tints) {
         if (tints.length == 0) {
            this.tintLayers = EMPTY_INTS;
         } else if (this.spareTints != null && Arrays.equals(this.spareTints, tints)) {
            this.tintLayers = this.spareTints;
         } else {
            this.tintLayers = tints.clone();
            this.spareTints = this.tintLayers;
         }
      }

      // A recycled call's hint was last attached to a submit of an earlier, finished frame (a record is replayed or recorded once a frame).
      VertexReplay.Hint freshHint() {
         VertexReplay.Hint h = this.spareHint;
         if (h == null) {
            return new VertexReplay.Hint();
         }
         this.spareHint = null;
         h.clear();
         return h;
      }

      boolean sameAs(SubmitReplay.Call o, float dx, float dy, float dz) {
         return this.kind == o.kind
            && this.order == o.order
            && this.model == o.model
            && sameState(this.state, o.state)
            && this.part == o.part
            && this.renderType == o.renderType
            && Objects.equals(this.uvMapping, o.uvMapping)
            && this.light == o.light
            && this.overlay == o.overlay
            && this.tint == o.tint
            && this.outline == o.outline
            && this.displayContext == o.displayContext
            && Arrays.equals(this.tintLayers, o.tintLayers)
            && Objects.equals(this.quads, o.quads)
            && this.foilType == o.foilType
            && Objects.equals(this.blockParts, o.blockParts)
            && this.textX == o.textX
            && this.textY == o.textY
            && this.textX1 == o.textX1
            && this.textY1 == o.textY1
            && Objects.equals(this.formattedText, o.formattedText)
            && this.dropShadow == o.dropShadow
            && this.displayMode == o.displayMode
            && this.textColor == o.textColor
            && this.backgroundColor == o.backgroundColor
            && SubmitReplay.samePose(this.pose, o.pose, dx, dy, dz);
      }

      private static boolean sameState(@Nullable Object a, @Nullable Object b) {
         if (a == b) {
            return true;
         }

         return a instanceof State p && b instanceof State q
            ? p.getClass() == q.getClass() && p.animationPos == q.animationPos && p.yRot == q.yRot && p.xRot == q.xRot
            : a instanceof Float && a.equals(b);
      }

      @Override
      public String toString() {
         return this.kind
            + "@"
            + this.order
            + " "
            + (this.model != null ? this.model.getClass().getSimpleName() : "")
            + (this.renderType != null ? " " + this.renderType : "")
            + (this.displayContext != null ? " " + this.displayContext : "");
      }
   }

   private enum Kind {
      MODEL,
      MODEL_PART,
      ITEM,
      BLOCK_MODEL,
      TEXT,
      TEXT_BACKGROUND,
      NAME_DISPLAY;
   }

   static final class CallList {
      private SubmitReplay.Call[] items = new SubmitReplay.Call[8];
      private int size;
      int usedFrame = Integer.MIN_VALUE;

      int size() {
         return this.size;
      }

      boolean isEmpty() {
         return this.size == 0;
      }

      SubmitReplay.Call get(int i) {
         if (i >= this.size) {
            throw new IndexOutOfBoundsException(i);
         }
         return this.items[i];
      }

      void clear() {
         this.size = 0;
      }

      // the next slot reset for (kind, order, pose); becomes part of the list only at commit()
      SubmitReplay.Call claim(SubmitReplay.Kind kind, int order, PoseStack poseStack) {
         if (this.size == this.items.length) {
            this.items = Arrays.copyOf(this.items, this.size * 2);
         }
         SubmitReplay.Call call = this.items[this.size];
         if (call == null) {
            call = new SubmitReplay.Call(kind, order, poseStack.last());
            this.items[this.size] = call;
         } else {
            call.reset(kind, order, poseStack.last());
         }
         return call;
      }

      void commit() {
         this.size++;
      }

      SubmitReplay.Call add(SubmitReplay.Kind kind, int order, PoseStack poseStack) {
         SubmitReplay.Call call = this.claim(kind, order, poseStack);
         this.commit();
         return call;
      }

      @Override
      public String toString() {
         StringBuilder b = new StringBuilder("[");
         for (int i = 0; i < this.size; i++) {
            b.append(i == 0 ? "" : ", ").append(this.items[i]);
         }
         return b.append(']').toString();
      }
   }

   public static final class Record {
      VertexReplay.Status status = VertexReplay.Status.SEEN;
      int lastFrame;
      int poseVersion;
      final float[] baseLinear = new float[9];
      float baseX;
      float baseY;
      float baseZ;
      double camX;
      double camY;
      double camZ;
      // committed calls: null or one of the two buffers; a recording fills the other one, so the compare sees both
      @Nullable CallList calls;
      private @Nullable CallList bufferA;
      private @Nullable CallList bufferB;
      int @Nullable [] counters;

      Record(int poseVersion) {
         this.poseVersion = poseVersion;
      }

      // never the committed buffer, nor one whose calls (hints, tints) were handed to submits earlier this frame
      CallList recordTarget(int frame) {
         boolean committedIsA = this.calls != null && this.calls == this.bufferA;
         CallList target = committedIsA ? this.bufferB : this.bufferA;
         if (target == null || target.usedFrame == frame) {
            target = new CallList();
            if (committedIsA) {
               this.bufferB = target;
            } else {
               this.bufferA = target;
            }
         }
         target.clear();
         target.usedFrame = frame;
         return target;
      }

      void reset(int poseVersion) {
         this.status = VertexReplay.Status.SEEN;
         this.lastFrame = 0;
         this.poseVersion = poseVersion;
         this.calls = null;
         this.counters = null;
      }
   }

   private static final class Recorder implements SubmitNodeCollector {
      OrderedSubmitNodeCollector target;
      @Nullable SubmitNodeCollector root;
      int order;
      CallList calls;
      boolean unsupported;
      @Nullable String why;
      private final SubmitReplay.Recorder top;

      Recorder() {
         this.order = -1;
         this.top = this;
      }

      private Recorder(SubmitReplay.Recorder top, OrderedSubmitNodeCollector target, int order) {
         this.target = target;
         this.root = null;
         this.order = order;
         this.calls = top.calls;
         this.top = top;
      }

      void reset(SubmitNodeCollector root, CallList calls) {
         this.target = root;
         this.root = root;
         this.order = -1;
         this.calls = calls;
         this.unsupported = false;
         this.why = null;
      }

      private void unsupported(String methodName) {
         this.top.unsupported = true;
         if (this.top.why == null) {
            this.top.why = methodName;
         }
      }

      @Override
      public OrderedSubmitNodeCollector order(int order) {
         SubmitNodeCollector root = this.top.root;
         if (root == null) {
            this.unsupported("order");
            return this;
         }

         return new SubmitReplay.Recorder(this.top, root.order(order), order);
      }

      @Override
      public <S> void submitModel(
         Model<? super S> model,
         S state,
         PoseStack poseStack,
         RenderType renderType,
         int lightCoords,
         int overlayCoords,
         int tintedColor,
         @Nullable UvMapping uvMapping,
         int outlineColor
      ) {
         SubmitReplay.Call call = this.calls.claim(SubmitReplay.Kind.MODEL, this.order, poseStack);
         call.model = model;
         call.state = state;
         call.renderType = renderType;
         call.light = lightCoords;
         call.overlay = overlayCoords;
         call.tint = tintedColor;
         call.uvMapping = uvMapping;
         call.outline = outlineColor;
         call.hint = call.freshHint();
         VertexReplay.pending = call.hint;
         try {
            this.target.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords, tintedColor, uvMapping, outlineColor);
         } finally {
            VertexReplay.pending = null;
         }
         this.calls.commit();
      }

      @Override
      public <S> void submitCrumblingOverlay(
         Model<? super S> model,
         S state,
         PoseStack poseStack,
         RenderType renderType,
         int lightCoords,
         int overlayCoords,
         int tintedColor,
         CrumblingOverlay crumblingOverlay
      ) {
         this.unsupported("submitCrumblingOverlay");
         this.target.submitCrumblingOverlay(model, state, poseStack, renderType, lightCoords, overlayCoords, tintedColor, crumblingOverlay);
      }

      @Override
      public void submitModelPart(
         ModelPart modelPart,
         PoseStack poseStack,
         RenderType renderType,
         int lightCoords,
         int overlayCoords,
         @Nullable UvMapping uvMapping,
         int tintedColor,
         int outlineColor
      ) {
         SubmitReplay.Call call = this.calls.claim(SubmitReplay.Kind.MODEL_PART, this.order, poseStack);
         call.part = modelPart;
         call.renderType = renderType;
         call.light = lightCoords;
         call.overlay = overlayCoords;
         call.uvMapping = uvMapping;
         call.tint = tintedColor;
         call.outline = outlineColor;
         this.target.submitModelPart(modelPart, poseStack, renderType, lightCoords, overlayCoords, uvMapping, tintedColor, outlineColor);
         this.calls.commit();
      }

      @Override
      public void submitItem(
         PoseStack poseStack,
         ItemDisplayContext displayContext,
         int lightCoords,
         int overlayCoords,
         int outlineColor,
         int[] tintLayers,
         ItemQuads quads,
         FoilType foilType
      ) {
         SubmitReplay.Call call = this.calls.claim(SubmitReplay.Kind.ITEM, this.order, poseStack);
         call.displayContext = displayContext;
         call.light = lightCoords;
         call.overlay = overlayCoords;
         call.outline = outlineColor;
         call.setTints(tintLayers);
         call.quads = quads;
         call.foilType = foilType;
         call.hint = call.freshHint();
         VertexReplay.pending = call.hint;
         try {
            this.target.submitItem(poseStack, displayContext, lightCoords, overlayCoords, outlineColor, tintLayers, quads, foilType);
         } finally {
            VertexReplay.pending = null;
         }
         this.calls.commit();
      }

      @Override
      public void submitShadow(PoseStack poseStack, float radius, List<ShadowPiece> pieces) {
         this.unsupported("submitShadow");
         this.target.submitShadow(poseStack, radius, pieces);
      }

      @Override
      public void submitNameTag(
         PoseStack poseStack, @Nullable Vec3 nameTagAttachment, int offset, Component name, boolean seeThrough, int lightCoords, CameraRenderState camera
      ) {
         this.unsupported("submitNameTag");
         this.target.submitNameTag(poseStack, nameTagAttachment, offset, name, seeThrough, lightCoords, camera);
      }

      @Override
      public void submitText(
         PoseStack poseStack,
         float x,
         float y,
         FormattedCharSequence string,
         boolean dropShadow,
         DisplayMode displayMode,
         int lightCoords,
         int color,
         int backgroundColor,
         int outlineColor
      ) {
         if (!this.top.unsupported) {
            SubmitReplay.Call call = this.calls.add(SubmitReplay.Kind.TEXT, this.order, poseStack);
            call.textX = x;
            call.textY = y;
            call.formattedText = string;
            call.dropShadow = dropShadow;
            call.displayMode = displayMode;
            call.light = lightCoords;
            call.textColor = color;
            call.backgroundColor = backgroundColor;
            call.outline = outlineColor;
         }
         this.target.submitText(poseStack, x, y, string, dropShadow, displayMode, lightCoords, color, backgroundColor, outlineColor);
      }

      @Override
      public void submitTextBackground(
         PoseStack poseStack, float x0, float y0, float x1, float y1, int color, DisplayMode displayMode, int lightCoords
      ) {
         if (!this.top.unsupported) {
            SubmitReplay.Call call = this.calls.add(SubmitReplay.Kind.TEXT_BACKGROUND, this.order, poseStack);
            call.textX = x0;
            call.textY = y0;
            call.textX1 = x1;
            call.textY1 = y1;
            call.textColor = color;
            call.displayMode = displayMode;
            call.light = lightCoords;
         }
         this.target.submitTextBackground(poseStack, x0, y0, x1, y1, color, displayMode, lightCoords);
      }

      @Override
      public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
         this.unsupported("submitFlame");
         this.target.submitFlame(poseStack, renderState, rotation);
      }

      @Override
      public void submitLeash(PoseStack poseStack, LeashState leashState) {
         this.unsupported("submitLeash");
         this.target.submitLeash(poseStack, leashState);
      }

      @Override
      public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState movingBlockRenderState, int outlineColor) {
         this.unsupported("submitMovingBlock");
         this.target.submitMovingBlock(poseStack, movingBlockRenderState, outlineColor);
      }

      @Override
      public void submitBlockModel(
         PoseStack poseStack, RenderType renderType, List<BlockStateModelPart> parts, int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor
      ) {
         SubmitReplay.Call call = this.calls.claim(SubmitReplay.Kind.BLOCK_MODEL, this.order, poseStack);
         call.renderType = renderType;
         call.blockParts = parts;
         call.setTints(tintLayers);
         call.light = lightCoords;
         call.overlay = overlayCoords;
         call.outline = outlineColor;
         call.hint = call.freshHint();
         VertexReplay.pending = call.hint;
         try {
            this.target.submitBlockModel(poseStack, renderType, parts, tintLayers, lightCoords, overlayCoords, outlineColor);
         } finally {
            VertexReplay.pending = null;
         }
         this.calls.commit();
      }

      @Override
      public void submitBreakingBlockModel(PoseStack poseStack, List<BlockStateModelPart> parts, int progress, boolean hasBreaking) {
         this.unsupported("submitBreakingBlockModel");
         this.target.submitBreakingBlockModel(poseStack, parts, progress, hasBreaking);
      }

      @Override
      public void submitShapeOutline(PoseStack poseStack, VoxelShape shape, RenderType renderType, int color, float width, boolean afterTerrain) {
         this.unsupported("submitShapeOutline");
         this.target.submitShapeOutline(poseStack, shape, renderType, color, width, afterTerrain);
      }

      @Override
      public void submitCustomGeometry(PoseStack poseStack, RenderType renderType, CustomGeometryRenderer customGeometryRenderer) {
         this.unsupported("submitCustomGeometry");
         this.target.submitCustomGeometry(poseStack, renderType, customGeometryRenderer);
      }

      @Override
      public void submitQuadParticleGroup(QuadParticleRenderState particles) {
         this.unsupported("submitQuadParticleGroup");
         this.target.submitQuadParticleGroup(particles);
      }

      @Override
      public void submitGizmoPrimitives(Group group, CameraRenderState camera, boolean onTop) {
         this.unsupported("submitGizmoPrimitives");
         this.target.submitGizmoPrimitives(group, camera, onTop);
      }

      @Override
      public <T extends SubmitNode> void submitCustom(SubmitRenderPhase<T> phase, T node) {
         this.unsupported("submitCustom");
         this.target.submitCustom(phase, node);
      }
   }
}
