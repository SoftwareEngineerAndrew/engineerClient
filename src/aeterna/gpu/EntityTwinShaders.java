package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * RetainedModelEngine's twin vertex shaders, generated on every pipeline compile from the live core/entity and
 * core/rendertype_outline sources (resource packs included). The pack's main() is kept as aeterna_twin_main; a new main() rebuilds
 * the inputs Cube.compile bakes (Position, Color, UV1, UV2, Normal) from mesh x instance in JOML's operation order, then calls it.
 * invariant gl_Position keeps EQUAL-depth decals over instanced parts stable. A source that can't be transformed safely leaves the
 * twin uncompiled: those submits stay on vanilla's path (reason shaderPatch, shown on the Entity Engine HUD).
 */
public final class EntityTwinShaders {
   public static final Identifier VANILLA_ENTITY = Identifier.withDefaultNamespace("core/entity");
   public static final Identifier VANILLA_OUTLINE = Identifier.withDefaultNamespace("core/rendertype_outline");

   /** Inputs the CPU path bakes per vertex, the type vanilla declares them with, and whether the twin rebuilds them. */
   static final String[] NAMES = {"Position", "Color", "UV1", "UV2", "Normal"};
   static final String[] TYPES = {"vec3", "vec4", "ivec2", "ivec2", "vec3"};
   static final String[] INSTANCE_INPUTS = {
      "layout(location = 8) in vec4 InstPose0;",
      "layout(location = 9) in vec4 InstPose1;",
      "layout(location = 10) in vec4 InstPose2;",
      "layout(location = 11) in vec4 InstNormal0;",
      "layout(location = 12) in vec4 InstNormal1;",
      "layout(location = 13) in vec4 InstNormal2;",
      "layout(location = 14) in ivec4 InstLightOverlay;",
      "layout(location = 15) in vec4 InstColor;"
   };
   static final int FIRST_INSTANCE_LOCATION = 8;

   /** Result of one transform: the twin source, or null + a reason. */
   public record Result(@Nullable String source, String reason) {
      public boolean ok() {
         return this.source != null;
      }
   }

   /** Per twin shader, refreshed every pipeline compile: where the source came from and whether it transformed. */
   public static final class Status {
      public volatile String origin = "notCompiledYet";
      public volatile String result = "-";
      public volatile boolean ok;
      public volatile int chars;
      public volatile long transforms;
      public volatile long failures;

      public String describe() {
         return this.origin + " " + (this.ok ? "ok" : "FAIL(" + this.result + ")");
      }
   }

   public static final Status ENTITY = new Status();
   public static final Status OUTLINE = new Status();

   private EntityTwinShaders() {
   }

   // ---------------------------------------------------------------- transform (pure; tests call it on modified sources)

   private static final Pattern VERSION = Pattern.compile("\\A(?:\\s|//[^\\n]*\\n|/\\*.*?\\*/)*#version[^\\n]*\\n", Pattern.DOTALL);
   private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)");
   private static final Pattern IN_LOCATION = Pattern.compile("layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*in\\b");

   private static Pattern decl(String name) {
      return Pattern.compile("(?m)^[ \\t]*(?:layout\\s*\\([^)]*\\)\\s*)?in\\s+(\\w+)\\s+" + name + "\\s*;");
   }

   private static final Pattern[] DECLS = new Pattern[NAMES.length];

   static {
      for (int i = 0; i < NAMES.length; i++) {
         DECLS[i] = decl(NAMES[i]);
      }
   }

   /** Comments blanked to spaces (same length), so token searches never match inside comments. */
   static String stripComments(String s) {
      char[] c = s.toCharArray();
      int i = 0;
      while (i < c.length) {
         if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '/') {
            while (i < c.length && c[i] != '\n') {
               c[i++] = ' ';
            }
         } else if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '*') {
            while (i < c.length && !(c[i] == '*' && i + 1 < c.length && c[i + 1] == '/')) {
               if (c[i] != '\n') {
                  c[i] = ' ';
               }
               i++;
            }
            if (i < c.length) {
               c[i++] = ' ';
               if (i < c.length) {
                  c[i++] = ' ';
               }
            }
         } else {
            i++;
         }
      }
      return new String(c);
   }

   private static boolean hasToken(String code, String token, int from, int to) {
      Matcher m = Pattern.compile("\\b" + Pattern.quote(token) + "\\b").matcher(code);
      m.region(from, to);
      return m.find();
   }

   /** The twin source for a vanilla / pack {@code core/entity} or {@code core/rendertype_outline} vertex source. */
   public static Result transform(@Nullable String original) {
      if (original == null) {
         return new Result(null, "missingSource");
      }
      String src = original.replace("\r\n", "\n");
      String code = stripComments(src);
      Matcher version = VERSION.matcher(code);
      if (!version.find()) {
         return new Result(null, "noVersionLine");
      }
      int versionEnd = version.end();
      for (String inst : INSTANCE_INPUTS) {
         String name = inst.substring(inst.lastIndexOf(' ') + 1, inst.length() - 1);
         if (hasToken(code, name, 0, code.length())) {
            return new Result(null, "nameClash:" + name);
         }
      }
      if (code.contains("aeterna_")) {
         return new Result(null, "nameClash:aeterna_");
      }
      Matcher loc = IN_LOCATION.matcher(code);
      while (loc.find()) {
         if (Integer.parseInt(loc.group(1)) >= FIRST_INSTANCE_LOCATION) {
            return new Result(null, "locationClash:" + loc.group(1));
         }
      }
      boolean[] present = new boolean[NAMES.length];
      int[] declStart = new int[NAMES.length];
      int[] declEnd = new int[NAMES.length];
      int insertAt = -1;
      for (int i = 0; i < NAMES.length; i++) {
         Matcher d = DECLS[i].matcher(code);
         if (!d.find()) {
            // a use without a declaration this transform recognizes would read the raw mesh value: refuse
            if (hasToken(code, NAMES[i], 0, code.length())) {
               return new Result(null, "unrecognizedDeclaration:" + NAMES[i]);
            }
            continue;
         }
         if (!TYPES[i].equals(d.group(1))) {
            return new Result(null, "inputType:" + NAMES[i] + "=" + d.group(1));
         }
         present[i] = true;
         declStart[i] = d.start();
         declEnd[i] = d.end();
         if (d.find()) {
            return new Result(null, "inputDeclaredTwice:" + NAMES[i]);
         }
         insertAt = Math.max(insertAt, declEnd[i]);
         if (Pattern.compile("#\\s*define\\s+" + NAMES[i] + "\\b").matcher(code).find()) {
            return new Result(null, "inputRedefined:" + NAMES[i]);
         }
      }
      if (!present[0]) {
         return new Result(null, "noPositionInput");
      }
      // every use of a rebuilt input must come after the redirect (the input's own declaration excepted)
      for (int i = 0; i < NAMES.length; i++) {
         if (!present[i]) {
            continue;
         }
         if (hasToken(code, NAMES[i], 0, declStart[i]) || hasToken(code, NAMES[i], declEnd[i], insertAt)) {
            return new Result(null, "usedBeforeDeclaration:" + NAMES[i]);
         }
      }
      if (hasToken(code, "gl_Position", 0, insertAt)) {
         return new Result(null, "glPositionBeforeInputs");
      }
      Matcher main = MAIN.matcher(code);
      if (!main.find(insertAt)) {
         return new Result(null, "noMainAfterInputs");
      }
      int mainStart = main.start();
      int mainEnd = main.end();
      if (main.find() || MAIN.matcher(code.substring(0, insertAt)).find()) {
         return new Result(null, "mainNotUnique");
      }

      StringBuilder out = new StringBuilder(src.length() + 4096);
      out.append(src, 0, versionEnd);
      out.append("#extension GL_ARB_gpu_shader5 : enable\n");
      out.append(src, versionEnd, insertAt);
      out.append("\n// ---- EngineerClient instanced twin (io.github.aeterna.gpu.EntityTwinShaders): inputs rebuilt from mesh x instance ----\n");
      for (String inst : INSTANCE_INPUTS) {
         out.append(inst).append('\n');
      }
      out.append("invariant gl_Position;\n");
      for (int i = 0; i < NAMES.length; i++) {
         if (present[i]) {
            out.append(TYPES[i]).append(" aeterna_").append(NAMES[i]).append(";\n");
            out.append("#define ").append(NAMES[i]).append(" aeterna_").append(NAMES[i]).append('\n');
         }
      }
      out.append("// ---- end of twin declarations ----\n");
      out.append(src, insertAt, mainStart);
      out.append("void aeterna_twin_main()");
      out.append(src, mainEnd, src.length());
      out.append("\n\n// ---- EngineerClient instanced twin entry point ----\n");
      for (int i = 0; i < NAMES.length; i++) {
         if (present[i]) {
            out.append("#undef ").append(NAMES[i]).append('\n');
         }
      }
      if (present[4]) {
         out.append(snormTable());
      }
      out.append("void main() {\n");
      out.append("    precise vec3 aeterna_p;\n");
      out.append("    aeterna_p.x = InstPose0.x * Position.x + (InstPose0.y * Position.y + (InstPose0.z * Position.z + InstPose0.w));\n");
      out.append("    aeterna_p.y = InstPose1.x * Position.x + (InstPose1.y * Position.y + (InstPose1.z * Position.z + InstPose1.w));\n");
      out.append("    aeterna_p.z = InstPose2.x * Position.x + (InstPose2.y * Position.y + (InstPose2.z * Position.z + InstPose2.w));\n");
      out.append("    aeterna_Position = aeterna_p;\n");
      if (present[4]) {
         out.append("    precise vec3 aeterna_n;\n");
         out.append("    aeterna_n.x = InstNormal0.x * Normal.x + (InstNormal0.y * Normal.y + InstNormal0.z * Normal.z);\n");
         out.append("    aeterna_n.y = InstNormal1.x * Normal.x + (InstNormal1.y * Normal.y + InstNormal1.z * Normal.z);\n");
         out.append("    aeterna_n.z = InstNormal2.x * Normal.x + (InstNormal2.y * Normal.y + InstNormal2.z * Normal.z);\n");
         out.append("    if (InstNormal0.w != 0.0) {\n        aeterna_n = normalize(aeterna_n);\n    }\n");
         out.append("    ivec3 aeterna_q = ivec3(trunc(clamp(aeterna_n, -1.0, 1.0) * 127.0)) + 127;\n");
         out.append("    aeterna_Normal = vec3(uintBitsToFloat(AETERNA_SNORM8[aeterna_q.x]), uintBitsToFloat(AETERNA_SNORM8[aeterna_q.y]), uintBitsToFloat(AETERNA_SNORM8[aeterna_q.z]));\n");
      }
      if (present[1]) {
         out.append("    aeterna_Color = Color * InstColor;\n");
      }
      if (present[2]) {
         out.append("    aeterna_UV1 = InstLightOverlay.zw;\n");
      }
      if (present[3]) {
         out.append("    aeterna_UV2 = InstLightOverlay.xy;\n");
      }
      out.append("    aeterna_twin_main();\n}\n");
      return new Result(out.toString(), "ok");
   }

   /** Float bits of k / 127 for k = -127..127 (= the SNORM8 decode of the byte BufferBuilder writes), computed in Java float. */
   static String snormTable() {
      StringBuilder sb = new StringBuilder(4096).append("const uint AETERNA_SNORM8[255] = uint[](");
      for (int k = -127; k <= 127; k++) {
         if (k > -127) {
            sb.append(k % 8 == 0 ? ",\n    " : ", ");
         }
         sb.append(String.format(Locale.ROOT, "0x%08Xu", Float.floatToRawIntBits((float)k / 127.0F)));
      }
      return sb.append(");\n").toString();
   }

   // ---------------------------------------------------------------- live source (ShaderManager.compilePipelines)

   /**
   * The compile's shader source with the two twin vertex shaders added (generated from the same source's vanilla / pack shaders).
   * Called on reload worker threads (compilePipelines) and the render thread (PipelineCache); the wrapper is immutable.
   */
   private static java.lang.ref.WeakReference<ShaderSource> lastLive = new java.lang.ref.WeakReference<>(null);
   private static @Nullable TwinSource lastWrapped;

   // One reload hands the same source to both compilePipelines calls (required + optional, concurrently) and to its PipelineCache
   // (later lazy compiles): one transform per reload, every caller gets the same wrapper.
   public static synchronized ShaderSource wrap(ShaderSource live) {
      if (live instanceof TwinSource) {
         return live;
      }
      if (lastLive.get() == live && lastWrapped != null) {
         return lastWrapped;
      }
      Result entity = transform(live.getShader(VANILLA_ENTITY, ShaderType.VERTEX));
      Result outline = transform(live.getShader(VANILLA_OUTLINE, ShaderType.VERTEX));
      record(ENTITY, VANILLA_ENTITY, live, entity);
      record(OUTLINE, VANILLA_OUTLINE, live, outline);
      TwinSource wrapped = new TwinSource(live, entity.source(), outline.source());
      lastLive = new java.lang.ref.WeakReference<>(live);
      lastWrapped = wrapped;
      return wrapped;
   }

   private static void record(Status s, Identifier id, ShaderSource live, Result r) {
      String text = live.getShader(id, ShaderType.VERTEX);
      s.origin = text == null ? "missing" : (sameAsVanillaJar(id, text) ? "vanilla" : "pack-override");
      s.ok = r.ok();
      s.result = r.reason();
      s.chars = r.source() == null ? 0 : r.source().length();
      s.transforms++;
      if (!r.ok()) {
         s.failures++;
         io.github.aeterna.Aeterna.LOG.error("[EntityModel][TwinShader] kind=transformFailed shader={} origin={} reason={} -> every submit drawn with it stays on vanilla's path (shaderPatch)",
            id, s.origin, r.reason());
      } else {
         io.github.aeterna.Aeterna.LOG.info("[EntityModel][TwinShader] kind=generated shader={} origin={} chars={}", id, s.origin, s.chars);
      }
   }

   /** True when the live source equals the copy in the game jar (no pack overrides this shader). */
   static boolean sameAsVanillaJar(Identifier id, String live) {
      String path = "assets/" + id.getNamespace() + "/shaders/" + id.getPath() + ".vsh";
      ClassLoader cl = net.minecraft.client.renderer.RenderPipelines.class.getClassLoader();
      try (InputStream in = cl == null ? null : cl.getResourceAsStream(path)) {
         if (in == null) {
            return false;
         }
         return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n").equals(live.replace("\r\n", "\n"));
      } catch (Exception e) {
         return false;
      }
   }

   /** True when the twin of a pipeline with this retained vertex shader has a generated source this reload. */
   public static boolean sourceOk(@Nullable Identifier twinVertexShader) {
      if (RetainedPipelines.ENTITY_VSH.equals(twinVertexShader)) {
         return ENTITY.ok;
      }
      if (RetainedPipelines.OUTLINE_VSH.equals(twinVertexShader)) {
         return OUTLINE.ok;
      }
      return true;
   }

   public static String describe() {
      return "entity.vsh " + ENTITY.describe() + " | outline.vsh " + OUTLINE.describe();
   }

   public static String json() {
      return String.format(Locale.ROOT,
         "{\"entity\": {\"origin\": \"%s\", \"ok\": %b, \"result\": \"%s\", \"chars\": %d, \"transforms\": %d, \"failures\": %d}, "
            + "\"outline\": {\"origin\": \"%s\", \"ok\": %b, \"result\": \"%s\", \"chars\": %d, \"transforms\": %d, \"failures\": %d}}",
         ENTITY.origin, ENTITY.ok, ENTITY.result.replace("\"", "'"), ENTITY.chars, ENTITY.transforms, ENTITY.failures,
         OUTLINE.origin, OUTLINE.ok, OUTLINE.result.replace("\"", "'"), OUTLINE.chars, OUTLINE.transforms, OUTLINE.failures);
   }

   /** Live source + the generated twins; never closes the source it wraps (the shader manager owns it). */
   static final class TwinSource implements ShaderSource {
      private final ShaderSource delegate;
      private final @Nullable String entity;
      private final @Nullable String outline;

      TwinSource(ShaderSource delegate, @Nullable String entity, @Nullable String outline) {
         this.delegate = delegate;
         this.entity = entity;
         this.outline = outline;
      }

      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
         if (type == ShaderType.VERTEX) {
            if (RetainedPipelines.ENTITY_VSH.equals(id)) {
               return this.entity;
            }
            if (RetainedPipelines.OUTLINE_VSH.equals(id)) {
               return this.outline;
            }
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
