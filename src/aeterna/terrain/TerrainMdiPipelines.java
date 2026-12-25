package io.github.aeterna.terrain;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import io.github.aeterna.Aeterna;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * The multi-draw-indirect twins of Sodium's terrain pipelines (project K).
 *
 * Shader: Sodium's own {@code sodium:blocks/block_layer_opaque} vertex source as loaded in the live shader source (resource packs
 * included), with only its per-region push-constant block swapped for a uniform block indexed by the draw's instance index
 * ({@link #patchVertexSource}). Served under {@link #MDI_VERTEX_SHADER} by a ShaderSource wrapper around the live one, so there is no
 * copied shader file that could drift: if Sodium's declaration block ever changes the patch finds nothing and the pass stays on
 * Sodium's path (reason shaderPatch). The fragment shader and every include are Sodium's, untouched.
 *
 * Pipeline: derived from the exact RenderPipeline Sodium is about to bind (every state, define, vertex format, bind group, OIT stage
 * variant), with the vertex shader swapped, the region bind group added and no push constants. Compiled asynchronously on the
 * background executor the first time Sodium's pipeline is seen; until it is ready the pass is drawn by Sodium (reason compiling), so
 * the switch never costs a synchronous shader compile on the render thread.
 *
 * Two variants per Sodium pipeline: copy (region pages in our ring, the previous MDI encoding) and direct (audit P1: region table
 * texel buffer + 16-byte camera/time push constants, draws Sodium's own indirect ring). Twins are keyed by pipeline content (audit B5)
 * and every creation step is guarded (audit B1): a failure marks the twin failed until the next resource reload.
 */
public final class TerrainMdiPipelines {
   private TerrainMdiPipelines() {
   }

   public static final Identifier SODIUM_VERTEX_SHADER = Identifier.fromNamespaceAndPath("sodium", "blocks/block_layer_opaque");
   public static final Identifier MDI_VERTEX_SHADER = Identifier.fromNamespaceAndPath("engineerclient", "terrain/block_layer_mdi");
   public static final String REGION_UNIFORM = "u_RegionDrawInfo";
   public static final BindGroupLayout REGION_GROUP = BindGroupLayout.builder().withUniform(REGION_UNIFORM, UniformType.UNIFORM_BUFFER).build();

   /** Sodium 0.9.4's per-region declarations in block_layer_opaque.vsh (push constants on Vulkan, plain uniforms on GL). */
   public static final String SODIUM_REGION_BLOCK = """
      #ifdef VULKAN
      layout(push_constant) uniform PC {
          vec3 u_RegionOffset;
          int u_CurrentTime;
          uint u_RegionID;
      };
      #else
      uniform vec3 u_RegionOffset;
      uniform int u_CurrentTime;
      uniform uint u_RegionID;
      #endif
      """;

   /**
    * Same three names, read from the region page (TerrainMdiEncoding) at the slot the draw's firstInstance selects; main() is
    * untouched, so every expression that used the push constants computes the same values. gl_InstanceIndex includes the base
    * instance on Vulkan (RenderPearl defines the macro below exactly then).
    */
   public static final String MDI_REGION_BLOCK = """
      #ifndef RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE
      #error "terrain MDI needs gl_InstanceIndex to include the draw's firstInstance"
      #endif
      // EngineerClient terrain multi-draw-indirect: Sodium's per-region push constants, one 32-byte slot per region
      layout(std140) uniform u_RegionDrawInfo {
          ivec4 u_RegionDrawData[%d];
      };
      #define u_RegionOffset intBitsToFloat(u_RegionDrawData[gl_InstanceIndex * 2].xyz)
      #define u_CurrentTime (u_RegionDrawData[gl_InstanceIndex * 2].w)
      #define u_RegionID uint(u_RegionDrawData[gl_InstanceIndex * 2 + 1].x)
      """.formatted(TerrainMdiEncoding.PAGE_IVEC4S);

   // --- audit P1: the direct encoding's twin (draws Sodium's own indirect ring; TerrainMdiEncoding "Direct encoding")
   public static final Identifier MDI_DIRECT_VERTEX_SHADER = Identifier.fromNamespaceAndPath("engineerclient", "terrain/block_layer_mdi_direct");
   public static final String TABLE_UNIFORM = "u_RegionTable";
   public static final BindGroupLayout TABLE_GROUP = BindGroupLayout.builder()
      .withUniform(TABLE_UNIFORM, UniformType.TEXEL_BUFFER, com.mojang.renderpearl.api.GpuFormat.RGBA32_SINT)
      .build();

   /**
    * Same three names, computed from the region table (one ivec4 per Sodium region id = the draw's firstInstance) and a 16-byte push
    * constant block written once per pass. u_RegionOffset = int subtraction then int -> float, exactly DefaultChunkRenderer's
    * getCameraTranslation; u_CurrentTime = now - creationTime with both relative to the table's base (TerrainMdiEncoding.directTime).
    */
   public static final String MDI_DIRECT_REGION_BLOCK = """
      #ifndef RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE
      #error "terrain MDI needs gl_InstanceIndex to include the draw's firstInstance"
      #endif
      // EngineerClient terrain multi-draw-indirect (direct): region table indexed by Sodium's region id (= firstInstance) + per-pass camera/time
      layout(push_constant) uniform PC {
          ivec3 u_CameraInt;
          int u_NowRel;
      };
      uniform isamplerBuffer u_RegionTable;
      #define u_RegionID uint(gl_InstanceIndex)
      #define u_RegionOffset vec3(texelFetch(u_RegionTable, gl_InstanceIndex).xyz - u_CameraInt)
      #define u_CurrentTime (u_NowRel - texelFetch(u_RegionTable, gl_InstanceIndex).w)
      """;

   public static final int V_COPY = 0;
   public static final int V_DIRECT = 1;
   public static final int VARIANTS = 2;
   public static final String[] VARIANT_NAMES = {"copy", "direct"};

   /** Sodium's vertex source with the region block swapped, or null when the block is not there exactly once. */
   public static @Nullable String patchVertexSource(@Nullable String sodiumSource) {
      return patch(sodiumSource, MDI_REGION_BLOCK);
   }

   /** The direct twin's vertex source (same rule as {@link #patchVertexSource}). */
   public static @Nullable String patchVertexSourceDirect(@Nullable String sodiumSource) {
      return patch(sodiumSource, MDI_DIRECT_REGION_BLOCK);
   }

   private static @Nullable String patch(@Nullable String sodiumSource, String block) {
      if (sodiumSource == null) {
         return null;
      }
      String src = sodiumSource.replace("\r\n", "\n");
      int at = src.indexOf(SODIUM_REGION_BLOCK);
      if (at < 0 || src.indexOf(SODIUM_REGION_BLOCK, at + 1) >= 0) {
         return null;
      }
      return src.substring(0, at) + block + src.substring(at + SODIUM_REGION_BLOCK.length());
   }

   /** The twin for {@code variant}: every state of {@code src} kept, the vertex shader and the region binding swapped. */
   public static RenderPipeline derive(RenderPipeline src, int variant) {
      return variant == V_DIRECT ? deriveDirect(src) : derive(src);
   }

   /** Direct twin: vertex shader swapped, region table group added, 16-byte push constants (camera int + now) instead of Sodium's 20. */
   public static RenderPipeline deriveDirect(RenderPipeline src) {
      var colors = src.getColorTargetStates().toArray(new com.mojang.renderpearl.api.pipeline.ColorTargetState[0]);
      var formats = src.getVertexFormatBindings().toArray(new com.mojang.renderpearl.api.vertex.VertexFormat[0]);
      RenderPipeline.Snippet snippet = new RenderPipeline.Snippet(
         Map.copyOf(src.getShaders()),
         Optional.of(src.getShaderDefines()),
         Optional.of(src.getBindGroupLayouts()),
         colors,
         colors.length,
         Optional.ofNullable(src.getDepthStencilState()),
         Optional.of(src.getPolygonMode()),
         Optional.of(src.isCull()),
         formats,
         Optional.of(src.getPrimitiveTopology()),
         TerrainMdiEncoding.PUSH_BYTES
      );
      return RenderPipeline.builder(snippet)
         .withLocation(Identifier.fromNamespaceAndPath("engineerclient", "terrain_mdi_direct/" + src.getLocation().getNamespace() + "/" + src.getLocation().getPath()))
         .withVertexShader(MDI_DIRECT_VERTEX_SHADER)
         .withBindGroupLayout(TABLE_GROUP)
         .withPushConstantSize(TerrainMdiEncoding.PUSH_BYTES)
         .build();
   }

   /**
    * Audit B5: a twin is identified by the CONTENT of Sodium's pipeline (+ variant), not its identity. Sodium rebuilds its
    * RenderPipeline objects whenever its compilation parameters change (ShaderChunkRenderer.compileProgram clears its maps, e.g. on
    * every spherical-fog toggle); an identity map then grew one entry (and one compiled GPU pipeline, never closed) per toggle.
    */
   public record ContentKey(
      int variant,
      Identifier location,
      Map<ShaderType, Identifier> shaders,
      net.minecraft.client.renderer.ShaderDefines defines,
      java.util.List<BindGroupLayout> groups,
      java.util.List<com.mojang.renderpearl.api.pipeline.ColorTargetState> colors,
      com.mojang.renderpearl.api.pipeline.@Nullable DepthStencilState depthStencil,
      com.mojang.renderpearl.api.pipeline.PolygonMode polygonMode,
      boolean cull,
      java.util.List<com.mojang.renderpearl.api.vertex.VertexFormat> formats,
      com.mojang.renderpearl.api.pipeline.PrimitiveTopology topology,
      int pushConstantSize
   ) {
      public static ContentKey of(RenderPipeline src, int variant) {
         // ArrayList copies: unused color targets / vertex bindings may be null slots
         return new ContentKey(variant, src.getLocation(), Map.copyOf(src.getShaders()), src.getShaderDefines(), new ArrayList<>(src.getBindGroupLayouts()),
            new ArrayList<>(src.getColorTargetStates()), src.getDepthStencilState(), src.getPolygonMode(), src.isCull(),
            new ArrayList<>(src.getVertexFormatBindings()), src.getPrimitiveTopology(), src.pushConstantSize());
      }
   }

   /** Every state of {@code src} kept; vertex shader swapped, region group added, push constants dropped. */
   public static RenderPipeline derive(RenderPipeline src) {
      var colors = src.getColorTargetStates().toArray(new com.mojang.renderpearl.api.pipeline.ColorTargetState[0]);
      var formats = src.getVertexFormatBindings().toArray(new com.mojang.renderpearl.api.vertex.VertexFormat[0]);
      RenderPipeline.Snippet snippet = new RenderPipeline.Snippet(
         Map.copyOf(src.getShaders()),
         Optional.of(src.getShaderDefines()),
         Optional.of(src.getBindGroupLayouts()),
         colors,
         colors.length,
         Optional.ofNullable(src.getDepthStencilState()),
         Optional.of(src.getPolygonMode()),
         Optional.of(src.isCull()),
         formats,
         Optional.of(src.getPrimitiveTopology()),
         0
      );
      return RenderPipeline.builder(snippet)
         .withLocation(Identifier.fromNamespaceAndPath("engineerclient", "terrain_mdi/" + src.getLocation().getNamespace() + "/" + src.getLocation().getPath()))
         .withVertexShader(MDI_VERTEX_SHADER)
         .withBindGroupLayout(REGION_GROUP)
         .build();
   }

   // --- live state (render thread; reload hook on the main thread = render thread)

   /** One twin: Sodium pipeline content + variant -> derived pipeline -> async compile. Public only for the headless B5 test (other package); not an API. */
   public static final class Entry {
      final ContentKey key;
      final int variant;
      final @Nullable RenderPipeline derived;
      /** Sodium's pipeline object last seen for this content (identity fast path; replaced, never accumulated: B5). */
      @Nullable RenderPipeline lastSource;
      @Nullable CompletableFuture<CompiledRenderPipeline.Pending> future;
      @Nullable CompiledRenderPipeline compiled;
      boolean failed;
      int failReason = TerrainDrawStats.R_PIPELINE_FAILED;
      long startNs;

      Entry(ContentKey key, int variant, @Nullable RenderPipeline derived, RenderPipeline source) {
         this.key = key;
         this.variant = variant;
         this.derived = derived;
         this.lastSource = source;
      }
   }

   private static final ArrayList<Entry> ENTRIES = new ArrayList<>();
   private static @Nullable ShaderSource liveSource;
   private static @Nullable PatchedSource patched;
   private static boolean patchFailed;
   /** Fallback reason of the last {@link #compiled} miss. */
   public static int lastMissReason;

   /**
    * The entry for Sodium's {@code src} in {@code entries}: identity hit, else a content hit (rebinds lastSource: Sodium rebuilt an
    * identical pipeline), else a new entry (derive guarded: a throw makes a failed entry, never retried until the next reload; B1).
    * Null = not a Sodium terrain pipeline. Pure apart from the counters, so the B5 rule is tested headless.
    */
   public static @Nullable Entry lookup(ArrayList<Entry> entries, RenderPipeline src, int variant) {
      for (int i = 0, n = entries.size(); i < n; i++) {
         Entry e = entries.get(i);
         if (e.lastSource == src && e.variant == variant) {
            return e;
         }
      }
      Identifier vsh = src.getShaders().get(ShaderType.VERTEX);
      if (!SODIUM_VERTEX_SHADER.equals(vsh)) {
         return null;
      }
      ContentKey key = ContentKey.of(src, variant);
      for (int i = 0, n = entries.size(); i < n; i++) {
         Entry e = entries.get(i);
         if (e.key.equals(key)) {
            e.lastSource = src;
            TerrainDrawStats.pipelineIdentityRebinds++;
            return e;
         }
      }
      RenderPipeline derived = null;
      Throwable error = null;
      try {
         derived = derive(src, variant);
      } catch (Throwable t) {
         error = t;
      }
      Entry e = new Entry(key, variant, derived, src);
      if (derived == null) {
         e.failed = true;
         e.failReason = TerrainDrawStats.R_PIPELINE_EXCEPTION;
         TerrainDrawStats.pipelineExceptions++;
         Aeterna.LOG.error("[TerrainDraw][Pipeline] kind=deriveException from={} variant={} error={} -> pass stays on Sodium's path until the next resource reload",
            src.getLocation(), VARIANT_NAMES[variant], String.valueOf(error));
      }
      entries.add(e);
      TerrainDrawStats.pipelinesDerived++;
      return e;
   }

   /** RenderSystem.setCurrentPipelineCache HEAD (resource reload): old shader sources are about to be closed. */
   public static void onPipelineCacheChanged(@Nullable PipelineCache next, @Nullable ShaderSource nextSource) {
      TerrainDrawStats.pipelineCacheSwaps++;
      TerrainMdiRenderer.clearTripwire("resourceReload");
      int closed = 0;
      int joined = 0;
      for (Entry e : ENTRIES) {
         if (e.future != null && !e.future.isDone()) {
            joined++;
         }
         if (e.future != null) {
            try {
               CompiledRenderPipeline.Pending pending = e.future.join();
               if (e.compiled == null && pending != null) {
                  e.compiled = pending.finishCompile();
               }
            } catch (Throwable ignored) {
               // compile failure: nothing to close
            }
         }
         if (e.compiled != null) {
            e.compiled.close();
            closed++;
         }
         e.future = null;
         e.compiled = null;
         // a reload is the one retry point: sources (resource packs) changed. Derive failures stay failed (derived is null).
         e.failed = e.derived == null;
      }
      liveSource = nextSource;
      patched = null;
      patchFailed = false;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Reload] kind=pipelineCacheSwap closedPipelines={} joinedCompiles={} entries={} source={}",
            closed, joined, ENTRIES.size(), nextSource == null ? "null" : nextSource.getClass().getSimpleName());
      }
   }

   /**
    * The compiled twin ({@code variant}) of Sodium's {@code src}, or null (reason in {@link #lastMissReason}) while unavailable.
    * Audit B1: never throws. Any exception (derive, shader source, compilePipeline, finishCompile) marks the entry failed (reason
    * pipelineException, loud log, counted) and the pass goes to Sodium's path; it is not retried every frame, only after a reload.
    */
   public static @Nullable CompiledRenderPipeline compiled(RenderPipeline src, int variant) {
      Entry e = null;
      try {
         e = lookup(ENTRIES, src, variant);
         if (e == null) {
            lastMissReason = TerrainDrawStats.R_FOREIGN_PIPELINE;
            return null;
         }
         return compiled(e);
      } catch (Throwable t) {
         TerrainDrawStats.pipelineExceptions++;
         if (e != null) {
            e.failed = true;
            e.failReason = TerrainDrawStats.R_PIPELINE_EXCEPTION;
            e.future = null;
         }
         Aeterna.LOG.error("[TerrainDraw][Pipeline] kind=exception from={} variant={} entry={} total={} -> pass stays on Sodium's path until the next resource reload",
            src.getLocation(), VARIANT_NAMES[variant], e == null ? "none" : "markedFailed", TerrainDrawStats.pipelineExceptions, t);
         lastMissReason = TerrainDrawStats.R_PIPELINE_EXCEPTION;
         return null;
      }
   }

   private static @Nullable CompiledRenderPipeline compiled(Entry e) {
      if (e.compiled != null) {
         return e.compiled;
      }
      if (e.failed) {
         lastMissReason = e.failReason;
         return null;
      }
      if (e.future == null) {
         PatchedSource source = source();
         if (source == null) {
            lastMissReason = patchFailed ? TerrainDrawStats.R_SHADER_PATCH : TerrainDrawStats.R_NO_SHADER_SOURCE;
            return null;
         }
         e.startNs = System.nanoTime();
         TerrainDrawStats.compilesStarted++;
         e.future = RenderSystem.getDevice().compilePipeline(e.derived, source, Util.backgroundExecutor());
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[TerrainDraw][Compile] kind=start pipeline={} variant={} defines={} groups={} push={}", e.derived.getLocation(),
               VARIANT_NAMES[e.variant], e.derived.getShaderDefines(), e.derived.getBindGroupLayouts().size(), e.derived.pushConstantSize());
         }
      }
      if (!e.future.isDone()) {
         lastMissReason = TerrainDrawStats.R_COMPILING;
         return null;
      }
      CompiledRenderPipeline compiled = null;
      Throwable error = null;
      try {
         CompiledRenderPipeline.Pending pending = e.future.join();
         compiled = pending == null ? null : pending.finishCompile();
      } catch (Throwable t) {
         error = t;
      }
      long ns = System.nanoTime() - e.startNs;
      TerrainDrawStats.compileNsTotal += ns;
      if (ns > TerrainDrawStats.compileNsMax) {
         TerrainDrawStats.compileNsMax = ns;
      }
      if (compiled == null) {
         e.failed = true;
         e.failReason = TerrainDrawStats.R_PIPELINE_FAILED;
         e.future = null;
         TerrainDrawStats.compilesFailed++;
         Aeterna.LOG.error("[TerrainDraw][Compile] kind=failed pipeline={} ms={} error={} -> this pass stays on Sodium's path until the next resource reload",
            e.derived.getLocation(), ns / 1_000_000L, error == null ? "finishCompile returned null" : error.toString());
         lastMissReason = TerrainDrawStats.R_PIPELINE_FAILED;
         return null;
      }
      e.compiled = compiled;
      TerrainDrawStats.compilesDone++;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Compile] kind=done pipeline={} ms={} (background thread; Sodium drew this pass meanwhile)",
            e.derived.getLocation(), ns / 1_000_000L);
      }
      return compiled;
   }

   private static @Nullable PatchedSource source() {
      if (patched != null) {
         return patched;
      }
      ShaderSource live = liveSource;
      if (live == null || patchFailed) {
         return null;
      }
      String sodium;
      try {
         sodium = live.getShader(SODIUM_VERTEX_SHADER, ShaderType.VERTEX);
      } catch (Throwable t) {
         patchFailed = true;
         TerrainDrawStats.pipelineExceptions++;
         Aeterna.LOG.error("[TerrainDraw][Shader] kind=sourceException -> every pass stays on Sodium's path until the next resource reload", t);
         return null;
      }
      String mdi = patchVertexSource(sodium);
      String direct = patchVertexSourceDirect(sodium);
      if (mdi == null || direct == null) {
         patchFailed = true;
         Aeterna.LOG.error("[TerrainDraw][Shader] kind=patchFailed sodiumSource={} chars={} -> Sodium's region push-constant block was not found exactly once; every pass stays on Sodium's path",
            sodium == null ? "missing" : "present", sodium == null ? 0 : sodium.length());
         return null;
      }
      patched = new PatchedSource(live, mdi, direct);
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[TerrainDraw][Shader] kind=patched from={} to={},{} chars={}->{},{}", SODIUM_VERTEX_SHADER, MDI_VERTEX_SHADER, MDI_DIRECT_VERTEX_SHADER,
            sodium.length(), mdi.length(), direct.length());
      }
      return patched;
   }

   public static int entryCount() {
      return ENTRIES.size();
   }

   public static int compiledCount() {
      int n = 0;
      for (Entry e : ENTRIES) {
         if (e.compiled != null) {
            n++;
         }
      }
      return n;
   }

   public static String describe() {
      ArrayList<String> parts = new ArrayList<>();
      for (Entry e : ENTRIES) {
         parts.add(VARIANT_NAMES[e.variant] + ":" + e.key.location().getPath() + (e.key.defines().flags().isEmpty() ? "" : e.key.defines().flags().toString())
            + (e.compiled != null ? "=ok" : e.failed ? "=FAILED(" + TerrainDrawStats.REASON_NAMES[e.failReason] + ")" : e.future != null ? "=compiling" : "=idle"));
      }
      return String.join(",", parts);
   }

   /** The live shader source with both MDI vertex shaders added; never closes the source it wraps (the pipeline cache owns it). */
   static final class PatchedSource implements ShaderSource {
      private final ShaderSource delegate;
      private final String vertex;
      private final String directVertex;

      PatchedSource(ShaderSource delegate, String vertex, String directVertex) {
         this.delegate = delegate;
         this.vertex = vertex;
         this.directVertex = directVertex;
      }

      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
         if (type == ShaderType.VERTEX && MDI_VERTEX_SHADER.equals(id)) {
            return this.vertex;
         }
         if (type == ShaderType.VERTEX && MDI_DIRECT_VERTEX_SHADER.equals(id)) {
            return this.directVertex;
         }
         return this.delegate.getShader(id, type);
      }

      @Override
      public ShaderSource.@Nullable CachedIncludeSource getInclude(Identifier id) {
         return this.delegate.getInclude(id);
      }

      @Override
      public void close() {
      }
   }
}
