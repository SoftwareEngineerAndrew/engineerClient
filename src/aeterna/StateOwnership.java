package io.github.aeterna;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

// Who owns what a render state's reference fields point at, per field, derived from the game jar (StateOwnershipScan, test) and
// shipped as /aeterna/state-ownership.txt: O = allocated by the state and refilled in place (hashed by content), OO = an owned
// container whose elements are owned too, OB = an owned container of borrowed elements, B = handed in from elsewhere (identity),
// L = borrowed and live (content changes behind the reference: never equal), X = never read for drawing (left out of the key).
// A field missing from the table was added by another mod: borrowed when its declared type is immutable(), else unknown.
public final class StateOwnership {
   static final byte UNKNOWN = 0;
   static final byte OWNED = 1;
   static final byte OWNED_DEEP = 2;
   static final byte BORROWED = 3;
   static final byte LIVE = 4;
   static final byte EXCLUDED = 5;
   static final String RESOURCE = "/aeterna/state-ownership.txt";
   // borrowed types whose drawn content changes while the reference stays (light read per vertex by MovingBlockRenderState)
   static final Set<String> LIVE_TYPES = Set.of("net/minecraft/world/level/lighting/LevelLightEngine");
   // reseeded before every read (scratchRandomSource): its content never reaches the submit
   static final Set<String> UNREAD = Set.of("net/minecraft/client/renderer/block/BlockModelRenderState.randomSource");

   // owned arrays reused across extracts whose live length is a sibling int field: elements past it are stale and never drawn
   static final Map<String, String> BOUNDS = Map.of("net/minecraft/client/renderer/item/ItemStackRenderState.layers", "activeLayerCount");

   private StateOwnership() {
   }

   static @org.jspecify.annotations.Nullable String bound(Field f) {
      return BOUNDS.get(f.getDeclaringClass().getName().replace('.', '/') + "." + f.getName());
   }

   // Declared types whose drawn content can't change while the reference stays, by the type itself (final fields, interned or
   // registry-bound; reviewed in StateOwnershipTest.REVIEW): identity is exact whoever stores the reference.
   static final Set<String> IMMUTABLE_TYPES = Set.of(
      "net/minecraft/client/renderer/rendertype/RenderType",
      "net/minecraft/client/renderer/texture/TextureAtlasSprite",
      "net/minecraft/client/resources/model/cuboid/ItemTransform",
      "net/minecraft/client/resources/model/geometry/ItemQuads",
      "net/minecraft/client/resources/model/sprite/Material$Baked",
      "net/minecraft/resources/Identifier",
      "net/minecraft/world/entity/EntityType",
      "net/minecraft/world/entity/player/PlayerSkin",
      "net/minecraft/world/item/component/ResolvableProfile",
      "net/minecraft/world/level/block/state/BlockState",
      "net/minecraft/world/phys/shapes/VoxelShape"
   );

   static byte mode(Field f) {
      Byte b = Table.MAP.get(f.getDeclaringClass().getName().replace('.', '/') + "." + f.getName());
      if (b != null) {
         return b;
      }
      // a field the jar doesn't declare (another mod's mixin): no store to derive ownership from, so it is classified by its type
      return immutable(f.getType()) ? BORROWED : UNKNOWN;
   }

   // identity (or content, for reference-free finals) is exact for every value of the type: enums, reviewed immutable types, final
   // classes without reference fields (StateKey.borrowed hashes them by content)
   static boolean immutable(Class<?> t) {
      if (t.isPrimitive() || t.isArray()) {
         return false;
      }
      if (t.isEnum() || IMMUTABLE_TYPES.contains(t.getName().replace('.', '/'))) {
         return true;
      }
      if (!java.lang.reflect.Modifier.isFinal(t.getModifiers())) {
         return false;
      }
      for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
         for (Field x : c.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(x.getModifiers()) && !x.getType().isPrimitive()) {
               return false;
            }
         }
      }
      return true;
   }

   static byte parse(String mode) {
      return switch (mode) {
         case "O", "OB" -> OWNED;
         case "OO" -> OWNED_DEEP;
         case "B" -> BORROWED;
         case "L" -> LIVE;
         case "X" -> EXCLUDED;
         default -> UNKNOWN;
      };
   }

   private static final class Table {
      static final Map<String, Byte> MAP = load();
   }

   private static Map<String, Byte> load() {
      Map<String, Byte> out = new HashMap<>();
      try (InputStream in = StateOwnership.class.getResourceAsStream(RESOURCE)) {
         if (in == null) {
            Aeterna.LOG.warn("[ReplayGate][Ownership] {} missing: every reference field is unknown (states key only while they are null)", RESOURCE);
            return out;
         }
         BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
         for (String line; (line = r.readLine()) != null; ) {
            int sp = line.indexOf(' ');
            if (sp > 0) {
               out.put(line.substring(0, sp), parse(line.substring(sp + 1).trim()));
            }
         }
      } catch (IOException e) {
         Aeterna.LOG.warn("[ReplayGate][Ownership] {} unreadable ({})", RESOURCE, e.toString());
      }
      return out;
   }
}
