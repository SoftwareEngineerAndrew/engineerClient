package io.github.aeterna;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.*;
import io.github.aeterna.gpu.RigidGpuBatchManager.RigidMesh;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import java.util.*;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.skull.SkullModelBase.State;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.*;
import net.minecraft.client.renderer.entity.state.EntityRenderState.*;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.*;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.Display.BillboardConstraints;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.lang.Math;
import org.joml.*;
import org.jspecify.annotations.Nullable;

public final class SubmitReplay {
   private static final float POSITION_TOLERANCE = 1.0E-4F;
   private static final int[] EMPTY_INTS = new int[0];
   public static long replayed, built;
   private static int frame;
   private static final boolean DEBUG = Boolean.getBoolean("aeterna.debugSubmit");
   private static final Map<String, Integer> reasons = new TreeMap<>();
   private static final PoseStack replayPose = new PoseStack();
   private static final Recorder REUSABLE_RECORDER = new Recorder();
   private static @Nullable Recorder current;
   private static @Nullable Record activeRecord;
   private static final ArrayDeque<@Nullable Record> NESTED_RECORDS = new ArrayDeque<>(4);
   private static final ArrayDeque<@Nullable Recorder> NESTED_RECORDERS = new ArrayDeque<>(4);

   private SubmitReplay() {}
   public static void newFrame() { frame++; if (DEBUG && frame % 600 == 0 && !reasons.isEmpty()) { Aeterna.LOG.info("Submit replay: {} replayed, {} run; why run: {}", replayed, built, reasons); reasons.clear(); } }
   private static void debug(String reason) { if (DEBUG) reasons.merge(reason, 1, Integer::sum); }

   private static String difference(List<Call> a, List<Call> b, float dx, float dy, float dz) {
      if (a.size() != b.size()) return "count " + a.size() + " -> " + b.size();
      for (int i = 0; i < a.size(); i++) {
         Call p = a.get(i), q = b.get(i);
         if (!p.sameAs(q, dx, dy, dz)) {
            return p.kind + " " + (p.kind != q.kind ? "kind" : p.order != q.order ? "order" : p.model != q.model ? "model"
               : !Call.sameState(p.state, q.state) ? "state " + (p.state == null ? "null" : p.state.getClass().getSimpleName())
               : p.part != q.part ? "part" : p.renderType != q.renderType ? "renderType" : p.uvMapping != q.uvMapping ? "uvMapping"
               : p.light != q.light ? "light" : p.overlay != q.overlay ? "overlay" : p.tint != q.tint ? "tint"
               : p.outline != q.outline ? "outline" : p.displayContext != q.displayContext ? "context"
               : !Arrays.equals(p.tintLayers, q.tintLayers) ? "tints" : !Objects.equals(p.quads, q.quads) ? "quads" : p.foilType != q.foilType ? "foil" : "pose");
         }
      }
      return "?";
   }

   public static boolean tryReplay(EntityRenderer<?, ?> renderer, EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
      if (!Aeterna.enabled || !Aeterna.submitReplay || !(state instanceof SubmitHolder holder) || !holder.aeterna$staticPose()) return false;
      Record record = holder.aeterna$submitRecord();
      if (record == null || record.lastFrame != frame - 1 || record.poseVersion != holder.aeterna$poseVersion() || record.status != VertexReplay.Status.READY || StateVerifier.active) return false;
      Matrix4f base = poseStack.last().pose();
      if (!VertexReplay.sameLinear9(record.baseLinear, base)) return false;

      record.lastFrame = frame;
      replay(renderer, state, record, poseStack, collector, camera, base.m30() - record.baseX, base.m31() - record.baseY, base.m32() - record.baseZ);
      replayed++;
      if (Aeterna.gpuRetained) { EntityResident res = holder.aeterna$resident(); if (res != null && res.mode == Mode.SETTLING) tryPromoteToGpu(res, state, record); }
      return true;
   }

   private static void rejectGpu(EntityResident resident, String reason) { Diagnostics.noteGpuReject(reason); resident.mode = Mode.RETAINED_ANIMATED; }

   private static void tryPromoteToGpu(EntityResident resident, EntityRenderState state, Record record) {
      List<Call> calls = record.calls;
      if (calls == null || calls.isEmpty()) {
         if (calls != null && resident.entity instanceof Interaction && state.nameTag == null && state.shadowRadius <= 0.0F
            && state.leashStates == null && state.outlineColor == 0 && !state.displayFireAnimation) {
            resident.promoteToEmptyHologram(SectionPos.asLong(resident.entity.blockPosition()),
               new AABB(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ), resident.affectedByCulling);
         }
         return;
      }
      if (resident.entity instanceof LivingEntity && !(resident.entity instanceof ArmorStand)) {
         long now = resident.entity.level().getGameTime();
         if (resident.settledTick < 0L) { resident.settledTick = now; return; }
         if (now - resident.settledTick < 10L) return;
      }
      if (state.outlineColor != 0 || state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation
         || SpatialVisibilityCache.isDisplayFireFast(resident.entity) || (state instanceof AvatarRenderState avatar && avatar.scoreText != null)
         || (state instanceof DisplayEntityRenderState display && (display.renderState == null || display.renderState.billboardConstraints() != BillboardConstraints.FIXED))) {
         rejectGpu(resident, state.outlineColor != 0 ? "outlineColor"
            : (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) ? "leashOrPassengerOrFire"
            : state instanceof AvatarRenderState ? "avatarScoreText" : "nonFixedDisplay");
         return;
      }

      boolean useOit = Minecraft.getInstance().gameRenderer.useImprovedTransparency(), rigidInstance = EntityResident.isRigidCandidate(resident.entity);
      float captureYaw = rigidInstance ? (resident.entity instanceof LivingEntity l ? l.yBodyRot : resident.entity.getYRot()) : 0.0F;
      float captureHeadDelta = rigidInstance && resident.entity instanceof LivingEntity l ? l.yHeadRot - l.yBodyRot : 0.0F;
      float captureXRot = rigidInstance ? resident.entity.getXRot() : 0.0F;
      boolean allowYaw = rigidInstance && captureXRot == 0.0F && !(resident.entity instanceof Display);
      float canonicalYaw = allowYaw ? captureYaw : 0.0F;
      long secKey = SectionPos.asLong(resident.entity.blockPosition());
      int ox = SectionPos.sectionToBlockCoord(SectionPos.x(secKey)), oy = SectionPos.sectionToBlockCoord(SectionPos.y(secKey)), oz = SectionPos.sectionToBlockCoord(SectionPos.z(secKey));
      double entityX = state.x, entityY = state.y, entityZ = state.z;

      List<RegionDrawSlice> slices = new ArrayList<>(calls.size());
      for (int i = 0, n = calls.size(); i < n; i++) {
         Call call = calls.get(i);
         if (call.kind == Kind.NAME_DISPLAY) continue;
         if (call.kind == Kind.TEXT || call.kind == Kind.TEXT_BACKGROUND) { rejectGpu(resident, "textSubmit"); return; }
         if (call.kind == Kind.ITEM && call.foilType == FoilType.SPECIAL) { rejectGpu(resident, "specialFoilItem"); return; }
         if (call.uvMapping != null || call.outline != 0) { rejectGpu(resident, call.uvMapping != null ? "uvMapping" : "callOutline"); return; }
         if (VertexReplay.isAnimatedHint(call.hint)) { rejectGpu(resident, "animatedHint:" + call.kind); return; }
         List<VertexReplay.ReadySnapshot> snapshots = VertexReplay.readySnapshots(call.hint, call.pose.pose(), record.camX, record.camY, record.camZ);
         if (snapshots == null) { if (++resident.settleFailures > 6) rejectGpu(resident, "settleTimeout:" + call.kind); return; }
         for (int s = 0, sn = snapshots.size(); s < sn; s++) {
            VertexReplay.ReadySnapshot snap = snapshots.get(s);
            if (VertexReplay.positionOffset(snap.format()) < 0) { rejectGpu(resident, "noPositionElement"); return; }
            GpuPassPhase phase = GpuPassPhase.classify(snap.renderType(), useOit);
            if (phase == null) { rejectGpu(resident, "phaseNull:" + ((RenderTypePrepareAccess)(Object)snap.renderType()).aeterna$name()); return; }
            byte[] localBytes = rigidInstance
               ? RigidGpuBatchManager.toEntityLocal(snap.data(), snap.format(), snap.vertexCount(), snap.camX(), snap.camY(), snap.camZ(), entityX, entityY, entityZ, canonicalYaw)
               : GpuRegionBatchManager.toRegionLocal(snap.data(), snap.format(), snap.vertexCount(), snap.camX(), snap.camY(), snap.camZ(), ox, oy, oz);
            slices.add(new RegionDrawSlice(phase, snap.renderType(), snap.renderType().primitiveTopology(), snap.format(), snap.vertexCount(), localBytes));
         }
      }
      if (slices.isEmpty()) return;

      resident.hasNameTag = state.nameTag != null; resident.cachedNameTag = state.nameTag; resident.cachedNameAttachment = state.nameTagAttachment;
      resident.cachedLightCoords = state.lightCoords; resident.cachedDiscrete = state.isDiscrete; resident.dirtyName = false;
      resident.hasShadow = state.shadowRadius > 0.0F && !state.shadowPieces.isEmpty(); resident.cachedShadowRadius = state.shadowRadius;
      resident.cachedShadows = resident.hasShadow ? List.copyOf(state.shadowPieces) : Collections.emptyList(); resident.legacyEntry = null;
      AABB cullBox = new AABB(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ);
      if (rigidInstance) {
         RigidMesh mesh = RigidGpuBatchManager.acquireMesh(slices); if (mesh == null) return;
         resident.promoteToRigidInstanceGpu(mesh, cullBox, resident.affectedByCulling, entityX, entityY, entityZ,
            allowYaw ? 0.0F : captureYaw, captureHeadDelta, captureXRot, allowYaw);
         return;
      }
      resident.promoteToRetainedGpu(secKey, slices, cullBox, resident.affectedByCulling);
   }

   public static SubmitNodeCollector beginRecord(EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
      if (activeRecord != null) { NESTED_RECORDS.push(activeRecord); NESTED_RECORDERS.push(current); activeRecord = null; current = null; }
      if (!Aeterna.enabled || !Aeterna.submitReplay || !(state instanceof SubmitHolder holder) || !holder.aeterna$staticPose()) return collector;

      Matrix4f base = poseStack.last().pose(); int poseVersion = holder.aeterna$poseVersion(); Record record = holder.aeterna$submitRecord();
      if (record == null || record.lastFrame < frame - 1 || record.poseVersion != poseVersion) {
         debug(record == null ? "new state" : "not drawn last frame");
         if (record == null) { record = new Record(poseVersion); holder.aeterna$setSubmitRecord(record); } else record.reset(poseVersion);
      } else if (!VertexReplay.sameLinear9(record.baseLinear, base)) return collector;
      if (record.lastFrame == frame) return collector;

      record.lastFrame = frame; built++;
      if (record.status == VertexReplay.Status.ANIMATED) { debug("animated"); return collector; }
      activeRecord = record; Recorder recorder = NESTED_RECORDERS.isEmpty() ? REUSABLE_RECORDER : new Recorder(); recorder.reset(collector);
      return current = recorder;
   }

   public static void endSubmit(EntityRenderState state, PoseStack poseStack) { endRecord(state, poseStack); }

   public static void endRecord(EntityRenderState state, PoseStack poseStack) {
      Record record = activeRecord; Recorder recorder = current;
      if (!NESTED_RECORDS.isEmpty()) { activeRecord = NESTED_RECORDS.pop(); current = NESTED_RECORDERS.pop(); } else { activeRecord = null; current = null; }
      if (record == null || recorder == null) return;

      Matrix4f m = poseStack.last().pose(); VertexReplay.copyLinear9(m, record.baseLinear); float x = m.m30(), y = m.m31(), z = m.m32();
      if (recorder.unsupported) {
         Diagnostics.noteUnsupportedSubmit(recorder.why == null ? "unknown" : recorder.why); debug("unsupported " + recorder.why);
         record.status = VertexReplay.Status.ANIMATED; record.calls = null; record.counters = null; recorder.calls = null; return;
      }
      float dx = x - record.baseX, dy = y - record.baseY, dz = z - record.baseZ;
      List<Call> was = record.calls, calls = recorder.calls; recorder.calls = null;
      boolean same = was != null && sameCalls(was, calls, dx, dy, dz);
      if (record.status == VertexReplay.Status.READY) StateVerifier.checkVertices("replayed submits", same, () -> "armor stand " + (was == null ? "-" : was.size() + " " + was) + " -> " + calls.size() + " " + calls);
      if (DEBUG) debug(record.status + (same ? " same" : (was == null ? " first" : " differs: " + difference(was, calls, dx, dy, dz))));

      VertexReplay.Status nextStatus = VertexReplay.nextStatus(record.status, same); record.status = nextStatus;
      if (nextStatus == VertexReplay.Status.ANIMATED) { record.calls = null; record.counters = null; }
      else {
         record.calls = calls; record.counters = ModCompat.readCounters(state);
         record.baseX = x; record.baseY = y; record.baseZ = z;
         record.camX = SpatialVisibilityCache.camX(); record.camY = SpatialVisibilityCache.camY(); record.camZ = SpatialVisibilityCache.camZ();
      }
   }

   private static void replay(EntityRenderer<?, ?> renderer, EntityRenderState state, Record record, PoseStack poseStack,
      SubmitNodeCollector collector, CameraRenderState camera, float dx, float dy, float dz) {
      List<Call> calls = Objects.requireNonNull(record.calls); int lastOrder = Integer.MIN_VALUE; OrderedSubmitNodeCollector lastTarget = collector;
      for (int i = 0, n = calls.size(); i < n; i++) {
         Call call = calls.get(i);
         if (call.kind == Kind.NAME_DISPLAY) {
            poseStack.pushPose(); setShifted(poseStack.last(), call.pose, dx, dy, dz);
            ((EntityRendererInvoker)renderer).aeterna$submitNameDisplay(state, poseStack, collector, camera); poseStack.popPose();
         } else {
            setShifted(replayPose.last(), call.pose, dx, dy, dz);
            OrderedSubmitNodeCollector target = call.order < 0 ? collector : (call.order != lastOrder ? (lastTarget = collector.order(lastOrder = call.order)) : lastTarget);
            if (call.hint == null) call.hint = new VertexReplay.Hint();
            VertexReplay.pending = call.hint;
            try { replayCallWith(target, call, replayPose); } finally { VertexReplay.pending = null; }
         }
      }
      ModCompat.writeCounters(state, record.counters);
   }

   private static void replayCallWith(OrderedSubmitNodeCollector target, Call c, PoseStack pose) {
      switch (c.kind) {
         case MODEL -> target.submitModel(c.model, c.state, pose, c.renderType, c.light, c.overlay, c.tint, c.uvMapping, c.outline);
         case MODEL_PART -> target.submitModelPart(c.part, pose, c.renderType, c.light, c.overlay, c.uvMapping, c.tint, c.outline);
         case ITEM -> target.submitItem(pose, c.displayContext, c.light, c.overlay, c.outline, c.tintLayers, c.quads, c.foilType);
         case BLOCK_MODEL -> target.submitBlockModel(pose, c.renderType, c.blockParts, c.tintLayers, c.light, c.overlay, c.outline);
         case TEXT -> target.submitText(pose, c.textX, c.textY, c.formattedText, c.dropShadow, c.displayMode, c.light, c.textColor, c.backgroundColor, c.outline);
         case TEXT_BACKGROUND -> target.submitTextBackground(pose, c.textX, c.textY, c.textX1, c.textY1, c.textColor, c.displayMode, c.light);
         default -> throw new IllegalStateException();
      }
   }

   private static void setShifted(Pose target, Pose source, float dx, float dy, float dz) {
      target.set(source);
      if (dx != 0.0F || dy != 0.0F || dz != 0.0F) { Matrix4f m = target.pose(); m.m30(m.m30() + dx); m.m31(m.m31() + dy); m.m32(m.m32() + dz); }
   }

   private static boolean sameCalls(List<Call> a, List<Call> b, float dx, float dy, float dz) {
      int n = a.size(); if (n != b.size()) return false;
      for (int i = 0; i < n; i++) if (!a.get(i).sameAs(b.get(i), dx, dy, dz)) return false;
      return true;
   }

   private static boolean samePose(Pose a, Pose b, float dx, float dy, float dz) {
      Matrix4f p = a.pose(), q = b.pose(); Matrix3f n = a.normal(), o = b.normal();
      return p.m00() == q.m00() && p.m01() == q.m01() && p.m02() == q.m02() && p.m03() == q.m03()
         && p.m10() == q.m10() && p.m11() == q.m11() && p.m12() == q.m12() && p.m13() == q.m13()
         && p.m20() == q.m20() && p.m21() == q.m21() && p.m22() == q.m22() && p.m23() == q.m23() && p.m33() == q.m33()
         && Math.abs(p.m30() + dx - q.m30()) <= POSITION_TOLERANCE && Math.abs(p.m31() + dy - q.m31()) <= POSITION_TOLERANCE && Math.abs(p.m32() + dz - q.m32()) <= POSITION_TOLERANCE
         && n.m00 == o.m00 && n.m01 == o.m01 && n.m02 == o.m02 && n.m10 == o.m10 && n.m11 == o.m11 && n.m12 == o.m12 && n.m20 == o.m20 && n.m21 == o.m21 && n.m22 == o.m22;
   }

   public static SubmitNodeCollector redirectNameDisplay(SubmitNodeCollector collector, PoseStack poseStack) {
      Recorder r = current;
      if (r != null && collector == r) { r.calls.add(new Call(Kind.NAME_DISPLAY, -1, poseStack)); return Objects.requireNonNull(r.root); }
      return collector;
   }

   private static final class Call {
      final Kind kind; final int order; final Pose pose;
      @Nullable Model model; @Nullable Object state; @Nullable ModelPart part; @Nullable RenderType renderType; @Nullable UvMapping uvMapping;
      int light, overlay, tint, outline, textColor, backgroundColor;
      @Nullable ItemDisplayContext displayContext; int @Nullable [] tintLayers; @Nullable ItemQuads quads; @Nullable FoilType foilType;
      @Nullable List<BlockStateModelPart> blockParts; float textX, textY, textX1, textY1;
      @Nullable FormattedCharSequence formattedText; boolean dropShadow; @Nullable DisplayMode displayMode; VertexReplay.@Nullable Hint hint;

      Call(Kind kind, int order, PoseStack poseStack) { this.kind = kind; this.order = order; this.pose = poseStack.last().copy(); }
      boolean sameAs(Call o, float dx, float dy, float dz) {
         return kind == o.kind && order == o.order && model == o.model && sameState(state, o.state) && part == o.part && renderType == o.renderType
            && Objects.equals(uvMapping, o.uvMapping) && light == o.light && overlay == o.overlay && tint == o.tint && outline == o.outline
            && displayContext == o.displayContext && Arrays.equals(tintLayers, o.tintLayers) && Objects.equals(quads, o.quads) && foilType == o.foilType
            && Objects.equals(blockParts, o.blockParts) && textX == o.textX && textY == o.textY && textX1 == o.textX1 && textY1 == o.textY1
            && Objects.equals(formattedText, o.formattedText) && dropShadow == o.dropShadow && displayMode == o.displayMode
            && textColor == o.textColor && backgroundColor == o.backgroundColor && samePose(pose, o.pose, dx, dy, dz);
      }
      private static boolean sameState(@Nullable Object a, @Nullable Object b) {
         return a == b || (a instanceof State p && b instanceof State q ? p.getClass() == q.getClass() && p.animationPos == q.animationPos && p.yRot == q.yRot && p.xRot == q.xRot : a instanceof Float && a.equals(b));
      }
      @Override public String toString() {
         return kind + "@" + order + " " + (model != null ? model.getClass().getSimpleName() : "") + (renderType != null ? " " + renderType : "") + (displayContext != null ? " " + displayContext : "");
      }
   }

   private enum Kind { MODEL, MODEL_PART, ITEM, BLOCK_MODEL, TEXT, TEXT_BACKGROUND, NAME_DISPLAY }

   public static final class Record {
      VertexReplay.Status status = VertexReplay.Status.SEEN; int lastFrame, poseVersion; final float[] baseLinear = new float[9];
      float baseX, baseY, baseZ; double camX, camY, camZ; @Nullable List<Call> calls; int @Nullable [] counters;
      Record(int poseVersion) { this.poseVersion = poseVersion; }
      void reset(int poseVersion) { status = VertexReplay.Status.SEEN; lastFrame = 0; this.poseVersion = poseVersion; calls = null; counters = null; }
   }

   private static final class Recorder implements SubmitNodeCollector {
      OrderedSubmitNodeCollector target; @Nullable SubmitNodeCollector root; int order = -1;
      List<Call> calls; boolean unsupported; @Nullable String why; private final Recorder top;

      Recorder() { this.top = this; }
      private Recorder(Recorder top, OrderedSubmitNodeCollector target, int order) { this.top = top; this.target = target; this.order = order; this.calls = top.calls; }
      void reset(SubmitNodeCollector root) { this.target = this.root = root; order = -1; calls = new ArrayList<>(8); unsupported = false; why = null; }
      private void unsupported(String method) { this.top.unsupported = true; if (this.top.why == null) this.top.why = method; }

      @Override public OrderedSubmitNodeCollector order(int order) { SubmitNodeCollector r = this.top.root; if (r == null) { unsupported("order"); return this; } return new Recorder(this.top, r.order(order), order); }

      @Override public <S> void submitModel(Model<? super S> m, S s, PoseStack ps, RenderType rt, int l, int o, int t, @Nullable UvMapping uv, int out) {
         Call c = new Call(Kind.MODEL, order, ps); c.model = m; c.state = s; c.renderType = rt; c.light = l; c.overlay = o; c.tint = t; c.uvMapping = uv; c.outline = out;
         VertexReplay.pending = c.hint = new VertexReplay.Hint();
         try { target.submitModel(m, s, ps, rt, l, o, t, uv, out); } finally { VertexReplay.pending = null; }
         calls.add(c);
      }
      @Override public void submitModelPart(ModelPart mp, PoseStack ps, RenderType rt, int l, int o, @Nullable UvMapping uv, int t, int out) {
         Call c = new Call(Kind.MODEL_PART, order, ps); c.part = mp; c.renderType = rt; c.light = l; c.overlay = o; c.uvMapping = uv; c.tint = t; c.outline = out;
         target.submitModelPart(mp, ps, rt, l, o, uv, t, out); calls.add(c);
      }
      @Override public void submitItem(PoseStack ps, ItemDisplayContext dc, int l, int o, int out, int[] tl, ItemQuads q, FoilType ft) {
         Call c = new Call(Kind.ITEM, order, ps); c.displayContext = dc; c.light = l; c.overlay = o; c.outline = out;
         c.tintLayers = tl.length == 0 ? EMPTY_INTS : tl.clone(); c.quads = q; c.foilType = ft;
         VertexReplay.pending = c.hint = new VertexReplay.Hint();
         try { target.submitItem(ps, dc, l, o, out, tl, q, ft); } finally { VertexReplay.pending = null; }
         calls.add(c);
      }
      @Override public void submitText(PoseStack ps, float x, float y, FormattedCharSequence s, boolean ds, DisplayMode dm, int l, int col, int bg, int out) {
         if (!this.top.unsupported) { Call c = new Call(Kind.TEXT, order, ps); c.textX = x; c.textY = y; c.formattedText = s; c.dropShadow = ds; c.displayMode = dm; c.light = l; c.textColor = col; c.backgroundColor = bg; c.outline = out; calls.add(c); }
         target.submitText(ps, x, y, s, ds, dm, l, col, bg, out);
      }
      @Override public void submitTextBackground(PoseStack ps, float x0, float y0, float x1, float y1, int col, DisplayMode dm, int l) {
         if (!this.top.unsupported) { Call c = new Call(Kind.TEXT_BACKGROUND, order, ps); c.textX = x0; c.textY = y0; c.textX1 = x1; c.textY1 = y1; c.textColor = col; c.displayMode = dm; c.light = l; calls.add(c); }
         target.submitTextBackground(ps, x0, y0, x1, y1, col, dm, l);
      }
      @Override public void submitBlockModel(PoseStack ps, RenderType rt, List<BlockStateModelPart> parts, int[] tl, int l, int o, int out) {
         Call c = new Call(Kind.BLOCK_MODEL, order, ps); c.renderType = rt; c.blockParts = parts; c.tintLayers = tl.length == 0 ? EMPTY_INTS : tl.clone(); c.light = l; c.overlay = o; c.outline = out;
         VertexReplay.pending = c.hint = new VertexReplay.Hint();
         try { target.submitBlockModel(ps, rt, parts, tl, l, o, out); } finally { VertexReplay.pending = null; }
         calls.add(c);
      }
      @Override public <S> void submitCrumblingOverlay(Model<? super S> m, S s, PoseStack ps, RenderType rt, int l, int o, int t, CrumblingOverlay co) { unsupported("submitCrumblingOverlay"); target.submitCrumblingOverlay(m, s, ps, rt, l, o, t, co); }
      @Override public void submitShadow(PoseStack ps, float r, List<ShadowPiece> p) { unsupported("submitShadow"); target.submitShadow(ps, r, p); }
      @Override public void submitNameTag(PoseStack ps, @Nullable Vec3 a, int o, Component n, boolean st, int l, CameraRenderState c) { unsupported("submitNameTag"); target.submitNameTag(ps, a, o, n, st, l, c); }
      @Override public void submitFlame(PoseStack ps, EntityRenderState rs, Quaternionf rot) { unsupported("submitFlame"); target.submitFlame(ps, rs, rot); }
      @Override public void submitLeash(PoseStack ps, LeashState ls) { unsupported("submitLeash"); target.submitLeash(ps, ls); }
      @Override public void submitMovingBlock(PoseStack ps, MovingBlockRenderState mb, int o) { unsupported("submitMovingBlock"); target.submitMovingBlock(ps, mb, o); }
      @Override public void submitBreakingBlockModel(PoseStack ps, List<BlockStateModelPart> p, int prog, boolean hb) { unsupported("submitBreakingBlockModel"); target.submitBreakingBlockModel(ps, p, prog, hb); }
      @Override public void submitShapeOutline(PoseStack ps, VoxelShape s, RenderType rt, int c, float w, boolean at) { unsupported("submitShapeOutline"); target.submitShapeOutline(ps, s, rt, c, w, at); }
      @Override public void submitCustomGeometry(PoseStack ps, RenderType rt, CustomGeometryRenderer cgr) { unsupported("submitCustomGeometry"); target.submitCustomGeometry(ps, rt, cgr); }
      @Override public void submitQuadParticleGroup(QuadParticleRenderState p) { unsupported("submitQuadParticleGroup"); target.submitQuadParticleGroup(p); }
      @Override public void submitGizmoPrimitives(Group g, CameraRenderState c, boolean ot) { unsupported("submitGizmoPrimitives"); target.submitGizmoPrimitives(g, c, ot); }
      @Override public <T extends SubmitNode> void submitCustom(SubmitRenderPhase<T> p, T n) { unsupported("submitCustom"); target.submitCustom(p, n); }
   }
}
