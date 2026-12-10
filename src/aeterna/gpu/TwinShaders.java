package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Every retained twin's vertex shader, generated once per shader reload from the live (resource-pack overridable) vanilla source
 * it replaces: core/text, core/item, core/entity, core/rendertype_outline. The source's main() is kept as aeterna_twin_main; a new
 * main() rebuilds the inputs the CPU path bakes per draw from mesh x instance, then calls it. So a pack's own vertex code, varyings
 * included, is what the twin runs, and its fragment shader links against it. A source that can't be transformed safely leaves that
 * kind's twins without a source: they fail to compile at reload and their draws stay on the CPU path (RetainedPipelines).
 */
public final class TwinShaders {
   /** One twin vertex shader: the vanilla shader it is generated from and the inputs it rebuilds from the instance. */
   public enum Kind {
      // Glyph quads built with an identity pose; the instance carries the pose and the light (color is written white).
      TEXT("text", "core/text", "retained_text", true, false, false, true, false, false),
      // putBakedQuad with an identity pose and light 0: color baked as vanilla, UV2 = the quad's emission (instance color white).
      ITEM("item", "core/item", "retained_item", true, false, true, true, true, true),
      // Cube.compile's bind-pose mesh is white: color, light, overlay, normal all come from the instance.
      ENTITY("entity", "core/entity", "retained_entity", true, true, true, true, true, false),
      OUTLINE("outline", "core/rendertype_outline", "retained_outline", true, true, true, true, true, false);

      public final String key;
      public final Identifier vanilla;
      public final Identifier twin;
      final boolean[] rebuilt;
      final boolean emissionLight;
      public final Status status = new Status();

      Kind(String key, String vanilla, String twin, boolean position, boolean color, boolean uv1, boolean uv2, boolean normal,
         boolean emissionLight) {
         this.key = key;
         this.vanilla = Identifier.withDefaultNamespace(vanilla);
         this.twin = Identifier.fromNamespaceAndPath("engineerclient", "core/" + twin);
         this.rebuilt = new boolean[]{position, color, uv1, uv2, normal};
         this.emissionLight = emissionLight;
      }

      public static @Nullable Kind ofVanilla(@Nullable Identifier vsh) {
         for (Kind k : VALUES) {
            if (k.vanilla.equals(vsh)) {
               return k;
            }
         }
         return null;
      }

      public static @Nullable Kind ofTwin(@Nullable Identifier vsh) {
         for (Kind k : VALUES) {
            if (k.twin.equals(vsh)) {
               return k;
            }
         }
         return null;
      }
   }

   public static final Kind[] VALUES = Kind.values();

   /** Inputs the CPU path bakes per vertex and the type vanilla declares them with. */
   static final String[] NAMES = {"Position", "Color", "UV1", "UV2", "Normal"};
   static final String[] TYPES = {"vec3", "vec4", "ivec2", "ivec2", "vec3"};
   private static final int POSITION = 0;
   private static final int COLOR = 1;
   private static final int UV1 = 2;
   private static final int UV2 = 3;
   private static final int NORMAL = 4;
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

   /** Per kind, refreshed every shader reload: where the source came from and whether it transformed. */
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

   private TwinShaders() {
   }

   // ---------------------------------------------------------------- transform (pure; tests call it on modified sources)

   private static final Pattern VERSION = Pattern.compile("\\A(?:\\s|//[^\\n]*\\n|/\\*.*?\\*/)*#version[^\\n]*\\n", Pattern.DOTALL);
   private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)");
   private static final Pattern IN_LOCATION = Pattern.compile("layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*in\\b");
   private static final Pattern DIRECTIVE = Pattern.compile("(?m)^[ \\t]*#[ \\t]*(\\w+)[^\\n]*");
   private static final Pattern MACRO_CHANGE = Pattern.compile("(?m)^[ \\t]*#[ \\t]*(?:define|undef|include)\\b");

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

   /** #if / #ifdef / #ifndef blocks open at an offset (outermost first), whether each is in its #else / #elif, and the end of each block's #endif line. */
   private record Conditionals(List<String> open, List<Boolean> inElse, List<Integer> endifEnd) {
   }

   /** The conditional blocks enclosing {@code at} (outermost first), or null when the directives don't balance. */
   private static @Nullable Conditionals enclosing(String code, int at) {
      List<String> open = new ArrayList<>();
      List<Boolean> inElse = new ArrayList<>();
      Matcher d = DIRECTIVE.matcher(code);
      int depthAt = -1;
      List<String> openAt = null;
      List<Boolean> elseAt = null;
      List<Integer> endifEnd = new ArrayList<>();
      while (d.find()) {
         if (depthAt < 0 && d.start() >= at) {
            depthAt = open.size();
            openAt = new ArrayList<>(open);
            elseAt = new ArrayList<>(inElse);
            for (int i = 0; i < depthAt; i++) {
               endifEnd.add(-1);
            }
         }
         switch (d.group(1)) {
            case "if", "ifdef", "ifndef" -> {
               open.add(d.group().trim());
               inElse.add(false);
            }
            case "else", "elif" -> {
               if (open.isEmpty()) {
                  return null;
               }
               inElse.set(inElse.size() - 1, true);
            }
            case "endif" -> {
               if (open.isEmpty()) {
                  return null;
               }
               int level = open.size() - 1;
               if (depthAt >= 0 && level < depthAt && endifEnd.get(level) < 0) {
                  endifEnd.set(level, d.end());
               }
               open.remove(level);
               inElse.remove(level);
            }
            default -> {
            }
         }
      }
      if (!open.isEmpty()) {
         return null;
      }
      if (depthAt < 0) {
         return new Conditionals(List.of(), List.of(), List.of());
      }
      return new Conditionals(openAt, elseAt, endifEnd);
   }

   /** The twin source for a vanilla / pack vertex source of {@code kind}'s vanilla shader. */
   public static Result transform(Kind kind, @Nullable String original) {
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
      List<String>[] guards = newGuards();
      int insertAt = -1;
      int firstGuarded = Integer.MAX_VALUE;
      for (int i = 0; i < NAMES.length; i++) {
         if (!kind.rebuilt[i]) {
            continue;
         }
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
         if (Pattern.compile("#\\s*define\\s+" + NAMES[i] + "\\b").matcher(code).find()) {
            return new Result(null, "inputRedefined:" + NAMES[i]);
         }
         Conditionals c = enclosing(code, declStart[i]);
         if (c == null) {
            return new Result(null, "unbalancedConditionals");
         }
         if (c.inElse().contains(Boolean.TRUE)) {
            return new Result(null, "conditionalDeclaration:" + NAMES[i]);
         }
         guards[i] = c.open();
         int after = c.endifEnd().isEmpty() ? declEnd[i] : c.endifEnd().get(0);
         if (!c.open().isEmpty()) {
            firstGuarded = Math.min(firstGuarded, declEnd[i]);
         }
         insertAt = Math.max(insertAt, after);
      }
      if (!present[POSITION]) {
         return new Result(null, "noPositionInput");
      }
      // a guard is re-evaluated after main(): nothing between may change the macros it reads
      if (firstGuarded != Integer.MAX_VALUE && MACRO_CHANGE.matcher(code).region(firstGuarded, code.length()).find()) {
         return new Result(null, "guardMayChange");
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
      Conditionals atMain = enclosing(code, mainStart);
      if (atMain == null || !atMain.open().isEmpty()) {
         return new Result(null, "mainInConditional");
      }

      StringBuilder out = new StringBuilder(src.length() + 4096);
      out.append(src, 0, versionEnd);
      out.append("#extension GL_ARB_gpu_shader5 : enable\n");
      out.append(src, versionEnd, insertAt);
      out.append("\n// ---- EngineerClient instanced twin (io.github.aeterna.gpu.TwinShaders): inputs rebuilt from mesh x instance ----\n");
      for (String inst : INSTANCE_INPUTS) {
         out.append(inst).append('\n');
      }
      out.append("invariant gl_Position;\n");
      for (int i = 0; i < NAMES.length; i++) {
         if (present[i]) {
            openGuard(out, guards[i]);
            out.append(TYPES[i]).append(" aeterna_").append(NAMES[i]).append(";\n");
            out.append("#define ").append(NAMES[i]).append(" aeterna_").append(NAMES[i]).append('\n');
            closeGuard(out, guards[i]);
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
      if (present[NORMAL]) {
         out.append(snormTable());
      }
      if (present[UV2] && kind.emissionLight) {
         // = LightCoordsUtil.lightCoordsWithEmission(light, emission); the mesh's UV2 holds the quad's emission packed both ways
         out.append("ivec2 aeterna_light(ivec2 light, ivec2 emission) {\n");
         out.append("    if (emission.x == 0 && emission.y == 0) {\n        return light;\n    }\n");
         out.append("    return max((light >> 4) & 15, emission >> 4) << 4;\n}\n");
      }
      out.append("void main() {\n");
      openGuard(out, guards[POSITION]);
      out.append("    precise vec3 aeterna_p;\n");
      out.append("    aeterna_p.x = InstPose0.x * Position.x + (InstPose0.y * Position.y + (InstPose0.z * Position.z + InstPose0.w));\n");
      out.append("    aeterna_p.y = InstPose1.x * Position.x + (InstPose1.y * Position.y + (InstPose1.z * Position.z + InstPose1.w));\n");
      out.append("    aeterna_p.z = InstPose2.x * Position.x + (InstPose2.y * Position.y + (InstPose2.z * Position.z + InstPose2.w));\n");
      out.append("    aeterna_Position = aeterna_p;\n");
      closeGuard(out, guards[POSITION]);
      if (present[NORMAL]) {
         openGuard(out, guards[NORMAL]);
         out.append("    precise vec3 aeterna_n;\n");
         out.append("    aeterna_n.x = InstNormal0.x * Normal.x + (InstNormal0.y * Normal.y + InstNormal0.z * Normal.z);\n");
         out.append("    aeterna_n.y = InstNormal1.x * Normal.x + (InstNormal1.y * Normal.y + InstNormal1.z * Normal.z);\n");
         out.append("    aeterna_n.z = InstNormal2.x * Normal.x + (InstNormal2.y * Normal.y + InstNormal2.z * Normal.z);\n");
         out.append("    if (InstNormal0.w != 0.0) {\n        aeterna_n = normalize(aeterna_n);\n    }\n");
         out.append("    ivec3 aeterna_q = ivec3(trunc(clamp(aeterna_n, -1.0, 1.0) * 127.0)) + 127;\n");
         out.append("    aeterna_Normal = vec3(uintBitsToFloat(AETERNA_SNORM8[aeterna_q.x]), uintBitsToFloat(AETERNA_SNORM8[aeterna_q.y]), uintBitsToFloat(AETERNA_SNORM8[aeterna_q.z]));\n");
         closeGuard(out, guards[NORMAL]);
      }
      if (present[COLOR]) {
         openGuard(out, guards[COLOR]);
         out.append("    aeterna_Color = Color * InstColor;\n");
         closeGuard(out, guards[COLOR]);
      }
      if (present[UV1]) {
         openGuard(out, guards[UV1]);
         out.append("    aeterna_UV1 = InstLightOverlay.zw;\n");
         closeGuard(out, guards[UV1]);
      }
      if (present[UV2]) {
         openGuard(out, guards[UV2]);
         out.append(kind.emissionLight ? "    aeterna_UV2 = aeterna_light(InstLightOverlay.xy, UV2);\n" : "    aeterna_UV2 = InstLightOverlay.xy;\n");
         closeGuard(out, guards[UV2]);
      }
      out.append("    aeterna_twin_main();\n}\n");
      return new Result(out.toString(), "ok");
   }

   @SuppressWarnings("unchecked")
   private static List<String>[] newGuards() {
      List<String>[] g = new List[NAMES.length];
      for (int i = 0; i < g.length; i++) {
         g[i] = List.of();
      }
      return g;
   }

   private static void openGuard(StringBuilder out, List<String> guard) {
      for (String line : guard) {
         out.append(line).append('\n');
      }
   }

   private static void closeGuard(StringBuilder out, List<String> guard) {
      for (int i = 0; i < guard.size(); i++) {
         out.append("#endif\n");
      }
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

   // ---------------------------------------------------------------- live source (ShaderManager.compilePipelines / apply)

   private static java.lang.ref.WeakReference<ShaderSource> lastLive = new java.lang.ref.WeakReference<>(null);
   private static @Nullable TwinSource lastWrapped;

   /**
    * The reload's shader source with every twin vertex shader added (generated from the same source's vanilla / pack shaders).
    * One reload hands the same source to both compilePipelines calls (required + optional, concurrently) and to its PipelineCache:
    * one transform per reload, every caller gets the same wrapper.
    */
   public static synchronized ShaderSource wrap(ShaderSource live) {
      if (live instanceof TwinSource) {
         return live;
      }
      if (lastLive.get() == live && lastWrapped != null) {
         return lastWrapped;
      }
      Result[] results = new Result[VALUES.length];
      for (Kind k : VALUES) {
         String text = live.getShader(k.vanilla, ShaderType.VERTEX);
         Result r = transform(k, text);
         results[k.ordinal()] = r;
         record(k, text, r);
      }
      TwinSource wrapped = new TwinSource(live, results);
      lastLive = new java.lang.ref.WeakReference<>(live);
      lastWrapped = wrapped;
      return wrapped;
   }

   private static void record(Kind k, @Nullable String text, Result r) {
      Status s = k.status;
      s.origin = origin(k.vanilla, text);
      s.ok = r.ok();
      s.result = r.reason();
      s.chars = r.source() == null ? 0 : r.source().length();
      s.transforms++;
      if (!r.ok()) {
         s.failures++;
      }
   }

   static String origin(Identifier id, @Nullable String text) {
      return text == null ? "missing" : (sameAsVanillaJar(id, text) ? "vanilla" : "pack-override");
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

   /** The derivation result of {@code kind} in the source a pipeline cache compiles with, or null when it isn't a twin source. */
   public static @Nullable Result resultIn(@Nullable ShaderSource source, Kind kind) {
      return source instanceof TwinSource t ? t.results[kind.ordinal()] : null;
   }

   public static String describe(Kind k) {
      return k.key + ".vsh " + k.status.describe();
   }

   /** Live source + the generated twins; never closes the source it wraps (the shader manager owns it). */
   static final class TwinSource implements ShaderSource {
      private final ShaderSource delegate;
      final Result[] results;

      TwinSource(ShaderSource delegate, Result[] results) {
         this.delegate = delegate;
         this.results = results;
      }

      @Override
      public @Nullable String getShader(Identifier id, ShaderType type) {
         if (type == ShaderType.VERTEX) {
            Kind k = Kind.ofTwin(id);
            if (k != null) {
               return this.results[k.ordinal()].source();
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
