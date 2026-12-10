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

   static byte mode(Field f) {
      Byte b = Table.MAP.get(f.getDeclaringClass().getName().replace('.', '/') + "." + f.getName());
      return b == null ? UNKNOWN : b;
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
