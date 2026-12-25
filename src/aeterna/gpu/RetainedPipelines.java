package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Instanced twins of vanilla's world text, item and entity pipelines (every OIT stage included): identical state (fragment shader,
 * defines, bind groups, blend, depth, cull, topology), vertex shader swapped for the twin generated from the live vanilla / pack
 * source ({@link TwinShaders}), plus binding 1 = one {@link #INSTANCE_FORMAT} record per drawn instance. The mesh in binding 0 is in
 * model-local space (built with an identity pose); the instance carries everything vanilla bakes per draw: the camera-relative
 * pose and normal matrix, the packed light, the overlay and the color.
 *
 * <p>Registered optional at client init (before the first resource reload), so every reload precompiles them. Which twins are
 * usable is decided once per pipeline cache ({@link #onPipelineCacheChanged}) from what that reload compiled: a twin that failed
 * (pack shader not transformable, compile or link error) has no compiled pipeline here, so the engines' record-time checks send its
 * draws down the CPU path, and nothing ever compiles a twin on the render thread.
 */
public final class RetainedPipelines {
   public static final Identifier TEXT_VSH = TwinShaders.Kind.TEXT.twin;
   public static final Identifier ITEM_VSH = TwinShaders.Kind.ITEM.twin;
   // Project J (RetainedModelEngine): per-ModelPart instancing of entity models and of their glowing outline pass.
   public static final Identifier ENTITY_VSH = TwinShaders.Kind.ENTITY.twin;
   public static final Identifier OUTLINE_VSH = TwinShaders.Kind.OUTLINE.twin;

   // 112 bytes: pose rows (camera-relative, row i = (m0i, m1i, m2i, m3i)), normal matrix rows (.w of row 0 = 1 when the pose's
   // normals are untrusted -> normalize, = PoseStack.Pose.transformNormal), light u/v + overlay u/v, color multiplier, pad.
   public static final int INSTANCE_STRIDE = 112;
   public static final VertexFormat INSTANCE_FORMAT = VertexFormat.builder(1)
      .addAttribute("InstPose0", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstPose1", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstPose2", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstNormal0", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstNormal1", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstNormal2", GpuFormat.RGBA32_FLOAT)
      .addAttribute("InstLightOverlay", GpuFormat.RGBA16_SINT)
      .addAttribute("InstColor", GpuFormat.RGBA8_UNORM)
      .addAttribute("InstPad", GpuFormat.R32_FLOAT)
      .build();

   private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Aeterna");
   private static final IdentityHashMap<RenderPipeline, RenderPipeline> TWINS = new IdentityHashMap<>();
   private static final List<String> SKIPPED = new ArrayList<>();
   private static boolean installed;

   private RetainedPipelines() {
   }

   /** Client init only (before the first resource reload). Idempotent. */
   public static synchronized void install() {
      if (installed) {
         return;
      }
      installed = true;
      for (RenderPipeline p : textSources()) {
         register(p);
      }
      for (RenderPipeline p : itemSources()) {
         register(p);
      }
      for (RenderPipeline p : modelSources()) {
         register(p);
      }
      if (io.github.aeterna.Tunables.devLogging) {
         LOG.info("[Retained][Pipelines] twins={} skipped={} {}", TWINS.size(), SKIPPED.size(), SKIPPED);
      }
   }

   public static List<RenderPipeline> textSources() {
      List<RenderPipeline> out = new ArrayList<>(List.of(
         RenderPipelines.TEXT,
         RenderPipelines.TEXT_GRAYSCALE,
         RenderPipelines.TEXT_POLYGON_OFFSET,
         RenderPipelines.TEXT_GRAYSCALE_POLYGON_OFFSET,
         RenderPipelines.TEXT_SEE_THROUGH,
         RenderPipelines.TEXT_GRAYSCALE_SEE_THROUGH
      ));
      addStages(out, RenderPipelines.OIT_TEXT);
      addStages(out, RenderPipelines.OIT_TEXT_GRAYSCALE);
      addStages(out, RenderPipelines.OIT_TEXT_POLYGON_OFFSET);
      addStages(out, RenderPipelines.OIT_TEXT_GRAYSCALE_POLYGON_OFFSET);
      return out;
   }

   // SPECIAL foil pipelines are not twinned: their glint UV3 is generated per vertex from the draw pose on the CPU.
   public static List<RenderPipeline> itemSources() {
      List<RenderPipeline> out = new ArrayList<>(List.of(
         RenderPipelines.ITEM_CUTOUT,
         RenderPipelines.ITEM_CUTOUT_GLINT,
         RenderPipelines.ITEM_TRANSLUCENT,
         RenderPipelines.ITEM_TRANSLUCENT_GLINT
      ));
      addStages(out, RenderPipelines.OIT_ITEM);
      addStages(out, RenderPipelines.OIT_ITEM_GLINT);
      return out;
   }

   /**
    * Every vanilla pipeline an entity model can be drawn with (vertex shader core/entity: cutout, translucent, armor, trims, eyes,
    * emissive, glint variants and every OIT stage of their sets; core/rendertype_outline: the glowing outline pass). Enumerated from
    * RenderPipelines' public static fields instead of a hand list, so a vanilla pipeline added later is twinned without a code change.
    * Pipelines built elsewhere (mods) have no twin: their model submits stay on vanilla's path (RetainedModelEngine reason noTwin).
    */
   public static List<RenderPipeline> modelSources() {
      List<RenderPipeline> out = new ArrayList<>();
      for (java.lang.reflect.Field f : RenderPipelines.class.getFields()) {
         if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
            continue;
         }
         Object v;
         try {
            v = f.get(null);
         } catch (IllegalAccessException e) {
            continue;
         }
         if (v instanceof RenderPipeline p) {
            addModelSource(out, p);
         } else if (v instanceof OitPipelineSet set) {
            for (OitStage stage : OitStage.values()) {
               addModelSource(out, set.getPipeline(stage));
            }
         }
      }
      return out;
   }

   private static void addModelSource(List<RenderPipeline> out, @Nullable RenderPipeline p) {
      if (p == null || out.contains(p)) {
         return;
      }
      TwinShaders.Kind k = TwinShaders.Kind.ofVanilla(p.getShaders().get(ShaderType.VERTEX));
      if (k == TwinShaders.Kind.ENTITY || k == TwinShaders.Kind.OUTLINE) {
         out.add(p);
      }
   }

   private static void addStages(List<RenderPipeline> out, OitPipelineSet set) {
      for (OitStage stage : OitStage.values()) {
         out.add(set.getPipeline(stage));
      }
   }

   private static void register(RenderPipeline source) {
      if (TWINS.containsKey(source)) {
         return;
      }
      RenderPipeline twin = buildTwin(source);
      if (twin == null) {
         SKIPPED.add(source.getLocation().toString());
         return;
      }
      TWINS.put(source, RenderPipelines.registerOptional(twin));
   }

   /** The retained vertex shader that replaces {@code source}'s, or null when its vertex shader is not text / item / entity / outline. */
   public static @Nullable Identifier twinVertexShader(RenderPipeline source) {
      TwinShaders.Kind k = TwinShaders.Kind.ofVanilla(source.getShaders().get(ShaderType.VERTEX));
      return k == null ? null : k.twin;
   }

   /** Same state as {@code source}, retained vertex shader, binding 1 = instance records. Null when not twinnable. */
   public static @Nullable RenderPipeline buildTwin(RenderPipeline source) {
      Identifier vsh = twinVertexShader(source);
      // GLINT_SPECIAL: the glint UV (UV3) is generated per vertex from the draw pose on the CPU (putBakedQuadWithGlint): not retainable
      if (vsh == null || source.getVertexFormatBinding(1) != null || source.getShaderDefines().flags().contains("GLINT_SPECIAL")
         || source.getShaderDefines().values().containsKey("GLINT_SPECIAL")) {
         return null;
      }
      List<@Nullable ColorTargetState> cts = source.getColorTargetStates();
      ColorTargetState[] colorTargets = new ColorTargetState[8];
      for (int i = 0; i < cts.size() && i < colorTargets.length; i++) {
         colorTargets[i] = cts.get(i);
      }
      List<@Nullable VertexFormat> bindings = source.getVertexFormatBindings();
      VertexFormat[] formats = new VertexFormat[16];
      for (int i = 0; i < bindings.size() && i < formats.length; i++) {
         formats[i] = bindings.get(i);
      }
      Map<ShaderType, Identifier> shaders = new EnumMap<>(ShaderType.class);
      shaders.putAll(source.getShaders());
      RenderPipeline.Snippet snippet = new RenderPipeline.Snippet(
         shaders,
         Optional.of(source.getShaderDefines()),
         Optional.of(source.getBindGroupLayouts()),
         colorTargets,
         Math.min(cts.size(), colorTargets.length),
         Optional.ofNullable(source.getDepthStencilState()),
         Optional.of(source.getPolygonMode()),
         Optional.of(source.isCull()),
         formats,
         Optional.of(source.getPrimitiveTopology()),
         source.pushConstantSize()
      );
      Identifier loc = Identifier.fromNamespaceAndPath("engineerclient", twinPath(source));
      return RenderPipeline.builder(snippet).withLocation(loc).withVertexShader(vsh).withVertexBinding(1, INSTANCE_FORMAT).build();
   }

   // Vanilla gives item_cutout / item_cutout_glint / item_cutout_glint_special one location (they differ by defines only) and the
   // optional-pipeline registry is keyed by location, so the twin's path also carries the sorted define names: unique per twin.
   public static String twinPath(RenderPipeline source) {
      StringBuilder sb = new StringBuilder("pipeline/retained/").append(source.getLocation().getNamespace()).append('/')
         .append(source.getLocation().getPath());
      java.util.TreeSet<String> names = new java.util.TreeSet<>(source.getShaderDefines().flags());
      names.addAll(source.getShaderDefines().values().keySet());
      for (String n : names) {
         sb.append('/').append(n.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_"));
      }
      return sb.toString();
   }

   /** The registered twin of {@code source} (compiled or not). Draw decisions use {@link #usable} / {@link #compiledTwin}. */
   public static @Nullable RenderPipeline twinFor(@Nullable RenderPipeline source) {
      return source == null ? null : TWINS.get(source);
   }

   public static int twinCount() {
      return TWINS.size();
   }

   public static List<String> skipped() {
      return SKIPPED;
   }

   public static Map<RenderPipeline, RenderPipeline> twinsView() {
      return java.util.Collections.unmodifiableMap(TWINS);
   }

   // ---------------------------------------------------------------- per pipeline cache (one shader reload): which twins compiled

   public static final int STATE_OK = 0;
   public static final int STATE_NO_TWIN = 1;
   public static final int STATE_SHADER_PATCH = 2;
   public static final int STATE_NOT_COMPILED = 3;

   /** Per twin kind, refreshed with every pipeline cache. */
   public static final class KindState {
      public int ok;
      public int failed;
      public String origin = "notCompiledYet";
      public String reason = "-";
      public String firstFailed = "-";
      public long reloads;
   }

   private static final KindState[] KIND_STATES = new KindState[TwinShaders.VALUES.length];

   static {
      for (int i = 0; i < KIND_STATES.length; i++) {
         KIND_STATES[i] = new KindState();
      }
   }

   private static final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> LIVE = new IdentityHashMap<>();
   private static final boolean[] DERIVED = new boolean[TwinShaders.VALUES.length];
   private static final IdentityHashMap<Object, Boolean> TYPE_USABLE = new IdentityHashMap<>();
   private static final OitStage[] STAGES = OitStage.values();

   /**
    * RenderSystem.setCurrentPipelineCache (end of every shader reload; render thread): the twins this cache holds compiled are
    * the only usable ones until the next cache. {@code compiled} is read, never compiled into.
    */
   public static synchronized void onPipelineCacheChanged(@Nullable Map<RenderPipeline, CompiledRenderPipeline> compiled, @Nullable ShaderSource source) {
      LIVE.clear();
      TYPE_USABLE.clear();
      if (compiled == null) {
         java.util.Arrays.fill(DERIVED, false);
         if (io.github.aeterna.Tunables.devLogging) {
            LOG.info("[Retained][Twins] no pipeline cache: every retained draw on the CPU path");
         }
         return;
      }
      for (TwinShaders.Kind k : TwinShaders.VALUES) {
         KindState st = KIND_STATES[k.ordinal()];
         TwinShaders.Result r = TwinShaders.resultIn(source, k);
         DERIVED[k.ordinal()] = r != null && r.ok();
         st.ok = 0;
         st.failed = 0;
         st.origin = r == null ? "noTwinSource" : k.status.origin;
         st.reason = r == null ? "noTwinSource" : r.ok() ? "-" : "transform:" + r.reason();
         st.firstFailed = "-";
         st.reloads++;
      }
      for (Map.Entry<RenderPipeline, RenderPipeline> e : TWINS.entrySet()) {
         RenderPipeline twin = e.getValue();
         TwinShaders.Kind k = TwinShaders.Kind.ofTwin(twin.getShaders().get(ShaderType.VERTEX));
         if (k == null) {
            continue;
         }
         KindState st = KIND_STATES[k.ordinal()];
         CompiledRenderPipeline c = compiled.get(twin);
         if (c != null) {
            LIVE.put(e.getKey(), c);
            st.ok++;
         } else {
            st.failed++;
            if ("-".equals(st.firstFailed)) {
               st.firstFailed = twin.getLocation().toString();
            }
            if ("-".equals(st.reason)) {
               st.reason = "compileFailed";
            }
         }
      }
      for (TwinShaders.Kind k : TwinShaders.VALUES) {
         KindState st = KIND_STATES[k.ordinal()];
         if (st.failed == 0) {
            if (io.github.aeterna.Tunables.devLogging) {
               LOG.info("[Retained][Twins] kind={} origin={} ok={} failed=0", k.key, st.origin, st.ok);
            }
         } else {
            LOG.warn("[Retained][Twins] kind={} origin={} ok={} failed={} reason={} first={} -> those draws stay on the CPU path",
               k.key, st.origin, st.ok, st.failed, st.reason, st.firstFailed);
         }
      }
   }

   /** Updates cached compiled twins after Pack Disabler swaps pipeline handles inside the active PipelineCache. */
   public static synchronized void refreshCompiledTwins(@Nullable Map<RenderPipeline, CompiledRenderPipeline> compiled) {
      if (compiled == null) {
         return;
      }
      for (Map.Entry<RenderPipeline, RenderPipeline> e : TWINS.entrySet()) {
         CompiledRenderPipeline c = compiled.get(e.getValue());
         if (c != null) {
            LIVE.put(e.getKey(), c);
         } else {
            LIVE.remove(e.getKey());
         }
      }
   }

   /** The compiled twin of {@code source} in the current pipeline cache, or null (no twin, or it failed this reload). Never compiles. */
   public static @Nullable CompiledRenderPipeline compiledTwin(@Nullable RenderPipeline source) {
      return source == null ? null : LIVE.get(source);
   }

   /** STATE_*: why {@code source} can or can't be drawn instanced with the current pipeline cache. */
   public static int state(@Nullable RenderPipeline source) {
      RenderPipeline twin = twinFor(source);
      if (twin == null) {
         return STATE_NO_TWIN;
      }
      if (LIVE.containsKey(source)) {
         return STATE_OK;
      }
      TwinShaders.Kind k = TwinShaders.Kind.ofTwin(twin.getShaders().get(ShaderType.VERTEX));
      return k != null && !DERIVED[k.ordinal()] ? STATE_SHADER_PATCH : STATE_NOT_COMPILED;
   }

   /** True when {@code base} and every OIT stage of {@code set} have a compiled twin: whatever stage a draw resolves to is drawable. */
   public static boolean usable(@Nullable RenderPipeline base, @Nullable OitPipelineSet set) {
      if (compiledTwin(base) == null) {
         return false;
      }
      if (set != null) {
         for (OitStage stage : STAGES) {
            if (compiledTwin(set.getPipeline(stage)) == null) {
               return false;
            }
         }
      }
      return true;
   }

   /** {@link #usable(RenderPipeline, OitPipelineSet)} of a render type, cached per type until the next pipeline cache. */
   public static boolean usable(RenderTypePrepareAccess type) {
      Boolean cached = TYPE_USABLE.get(type);
      if (cached != null) {
         return cached;
      }
      boolean ok = compiledTwin(type.aeterna$resolvePipeline(null)) != null;
      if (ok && type.aeterna$hasOit()) {
         for (OitStage stage : STAGES) {
            if (compiledTwin(type.aeterna$resolvePipeline(stage)) == null) {
               ok = false;
               break;
            }
         }
      }
      TYPE_USABLE.put(type, ok ? Boolean.TRUE : Boolean.FALSE);
      return ok;
   }

   public static KindState kindState(TwinShaders.Kind k) {
      return KIND_STATES[k.ordinal()];
   }

   public static String describe(TwinShaders.Kind k) {
      KindState st = KIND_STATES[k.ordinal()];
      return k.key + " " + st.origin + " " + st.ok + "/" + (st.ok + st.failed) + (st.failed == 0 ? "" : " FAIL(" + st.reason + ")");
   }

   public static String json() {
      StringBuilder sb = new StringBuilder(512).append('{');
      for (TwinShaders.Kind k : TwinShaders.VALUES) {
         KindState st = KIND_STATES[k.ordinal()];
         TwinShaders.Status ts = k.status;
         if (k.ordinal() > 0) {
            sb.append(", ");
         }
         sb.append(String.format(java.util.Locale.ROOT,
            "\"%s\": {\"origin\": \"%s\", \"derived\": %b, \"ok\": %d, \"failed\": %d, \"reason\": \"%s\", \"firstFailed\": \"%s\", \"reloads\": %d, \"chars\": %d, \"transforms\": %d, \"transformFailures\": %d}",
            k.key, st.origin, DERIVED[k.ordinal()], st.ok, st.failed, st.reason.replace("\"", "'"), st.firstFailed, st.reloads, ts.chars, ts.transforms, ts.failures));
      }
      return sb.append('}').toString();
   }
}
