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
import java.util.IdentityHashMap;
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

   /** Sodium's vertex source with the region block swapped, or null when the block is not there exactly once. */
   public static @Nullable String patchVertexSource(@Nullable String sodiumSource) {
      if (sodiumSource == null) {
         return null;
      }
      String src = sodiumSource.replace("\r\n", "\n");
      int at = src.indexOf(SODIUM_REGION_BLOCK);
      if (at < 0 || src.indexOf(SODIUM_REGION_BLOCK, at + 1) >= 0) {
         return null;
      }
      return src.substring(0, at) + MDI_REGION_BLOCK + src.substring(at + SODIUM_REGION_BLOCK.length());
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

   private static final class Entry {
      final RenderPipeline derived;
      @Nullable CompletableFuture<CompiledRenderPipeline.Pending> future;
      @Nullable CompiledRenderPipeline compiled;
      boolean failed;
      long startNs;

      Entry(RenderPipeline derived) {
         this.derived = derived;
      }
   }

   private static final IdentityHashMap<RenderPipeline, Entry> ENTRIES = new IdentityHashMap<>();
   private static @Nullable ShaderSource liveSource;
   private static @Nullable PatchedSource patched;
   private static boolean patchFailed;
   /** Fallback reason of the last {@link #compiled} miss. */
   public static int lastMissReason;

   /** RenderSystem.setCurrentPipelineCache HEAD (resource reload): old shader sources are about to be closed. */
   public static void onPipelineCacheChanged(@Nullable PipelineCache next, @Nullable ShaderSource nextSource) {
      TerrainDrawStats.pipelineCacheSwaps++;
      int closed = 0;
      int joined = 0;
      for (Entry e : ENTRIES.values()) {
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
         e.failed = false;
      }
      liveSource = nextSource;
      patched = null;
      patchFailed = false;
      Aeterna.LOG.info("[TerrainDraw][Reload] kind=pipelineCacheSwap closedPipelines={} joinedCompiles={} entries={} source={}",
         closed, joined, ENTRIES.size(), nextSource == null ? "null" : nextSource.getClass().getSimpleName());
   }

   /** The compiled MDI twin of Sodium's {@code src}, or null (reason in {@link #lastMissReason}) while unavailable. */
   public static @Nullable CompiledRenderPipeline compiled(RenderPipeline src) {
      Entry e = ENTRIES.get(src);
      if (e == null) {
         Identifier vsh = src.getShaders().get(ShaderType.VERTEX);
         if (!SODIUM_VERTEX_SHADER.equals(vsh)) {
            lastMissReason = TerrainDrawStats.R_FOREIGN_PIPELINE;
            return null;
         }
         e = new Entry(derive(src));
         ENTRIES.put(src, e);
         TerrainDrawStats.pipelinesDerived++;
      }
      if (e.compiled != null) {
         return e.compiled;
      }
      if (e.failed) {
         lastMissReason = TerrainDrawStats.R_PIPELINE_FAILED;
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
         Aeterna.LOG.info("[TerrainDraw][Compile] kind=start pipeline={} from={} defines={} groups={}", e.derived.getLocation(), src.getLocation(),
            src.getShaderDefines(), src.getBindGroupLayouts().size() + 1);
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
         e.future = null;
         TerrainDrawStats.compilesFailed++;
         Aeterna.LOG.error("[TerrainDraw][Compile] kind=failed pipeline={} ms={} error={} -> this pass stays on Sodium's path until the next resource reload",
            e.derived.getLocation(), ns / 1_000_000L, error == null ? "finishCompile returned null" : error.toString());
         lastMissReason = TerrainDrawStats.R_PIPELINE_FAILED;
         return null;
      }
      e.compiled = compiled;
      TerrainDrawStats.compilesDone++;
      Aeterna.LOG.info("[TerrainDraw][Compile] kind=done pipeline={} ms={} (background thread; Sodium drew this pass meanwhile)",
         e.derived.getLocation(), ns / 1_000_000L);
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
      String sodium = live.getShader(SODIUM_VERTEX_SHADER, ShaderType.VERTEX);
      String mdi = patchVertexSource(sodium);
      if (mdi == null) {
         patchFailed = true;
         Aeterna.LOG.error("[TerrainDraw][Shader] kind=patchFailed sodiumSource={} chars={} -> Sodium's region push-constant block was not found exactly once; every pass stays on Sodium's path",
            sodium == null ? "missing" : "present", sodium == null ? 0 : sodium.length());
         return null;
      }
      patched = new PatchedSource(live, mdi);
      Aeterna.LOG.info("[TerrainDraw][Shader] kind=patched from={} to={} chars={}->{}", SODIUM_VERTEX_SHADER, MDI_VERTEX_SHADER, sodium.length(), mdi.length());
      return patched;
   }

   public static int entryCount() {
      return ENTRIES.size();
   }

   public static int compiledCount() {
      int n = 0;
      for (Entry e : ENTRIES.values()) {
         if (e.compiled != null) {
            n++;
         }
      }
      return n;
   }

   public static String describe() {
      ArrayList<String> parts = new ArrayList<>();
      for (Map.Entry<RenderPipeline, Entry> me : ENTRIES.entrySet()) {
         Entry e = me.getValue();
         parts.add(me.getKey().getLocation().getPath() + (e.compiled != null ? "=ok" : e.failed ? "=FAILED" : e.future != null ? "=compiling" : "=idle"));
      }
      return String.join(",", parts);
   }

   /** The live shader source with the MDI vertex shader added; never closes the source it wraps (the pipeline cache owns it). */
   static final class PatchedSource implements ShaderSource {
      private final ShaderSource delegate;
      private final String vertex;

      PatchedSource(ShaderSource delegate, String vertex) {
         this.delegate = delegate;
         this.vertex = vertex;
      }

      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
         if (type == ShaderType.VERTEX && MDI_VERTEX_SHADER.equals(id)) {
            return this.vertex;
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
