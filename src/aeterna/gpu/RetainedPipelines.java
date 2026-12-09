package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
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
 * Instanced twins of vanilla's world text and item pipelines (every OIT stage included): identical state (shaders' fragment half,
 * defines, bind groups, blend, depth, cull, topology), vertex shader swapped for engineerclient:core/retained_text or
 * retained_item, plus binding 1 = one {@link #INSTANCE_FORMAT} record per drawn instance. The mesh in binding 0 is in
 * model-local space (built with an identity pose); the instance carries everything vanilla bakes per draw: the camera-relative
 * pose and normal matrix, the packed light and the overlay. So one retained mesh serves every light, overlay and position, and
 * a later per-ModelPart instancing pass can reuse the same record and twin builder.
 *
 * <p>Registered optional at client init (before the first resource reload, so they are precompiled): a twin that fails to
 * compile only sends its draws back to the CPU path ({@link #twinFor} returns null, counted by the caller).
 */
public final class RetainedPipelines {
   public static final Identifier TEXT_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/retained_text");
   public static final Identifier ITEM_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/retained_item");
   // Project J (RetainedModelEngine): per-ModelPart instancing of entity models and of their glowing outline pass.
   public static final Identifier ENTITY_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/retained_entity");
   public static final Identifier OUTLINE_VSH = Identifier.fromNamespaceAndPath("engineerclient", "core/retained_outline");
   private static final Identifier VANILLA_TEXT_VSH = Identifier.withDefaultNamespace("core/text");
   private static final Identifier VANILLA_ITEM_VSH = Identifier.withDefaultNamespace("core/item");
   private static final Identifier VANILLA_ENTITY_VSH = Identifier.withDefaultNamespace("core/entity");
   private static final Identifier VANILLA_OUTLINE_VSH = Identifier.withDefaultNamespace("core/rendertype_outline");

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
      io.github.aeterna.Aeterna.LOG.info("[Retained][Pipelines] twins={} skipped={} {}", TWINS.size(), SKIPPED.size(), SKIPPED);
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
      Identifier vsh = p.getShaders().get(ShaderType.VERTEX);
      if (VANILLA_ENTITY_VSH.equals(vsh) || VANILLA_OUTLINE_VSH.equals(vsh)) {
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
      Identifier vsh = source.getShaders().get(ShaderType.VERTEX);
      if (VANILLA_TEXT_VSH.equals(vsh)) {
         return TEXT_VSH;
      }
      if (VANILLA_ITEM_VSH.equals(vsh)) {
         return ITEM_VSH;
      }
      if (VANILLA_ENTITY_VSH.equals(vsh)) {
         return ENTITY_VSH;
      }
      if (VANILLA_OUTLINE_VSH.equals(vsh)) {
         return OUTLINE_VSH;
      }
      return null;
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
}
