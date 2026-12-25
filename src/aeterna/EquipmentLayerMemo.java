package io.github.aeterna;

import java.util.IdentityHashMap;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * P13: EquipmentLayerRenderer.renderLayers (26.3 javap) builds a LayerTextureKey record per layer per draw and looks it up in a
 * Util.memoize map (equals/hashCode over the record and the Layer record), then RenderTypes.armorCutoutNoCull[Glint] looks the
 * Identifier up in another Util.memoize map. Both memo maps are never cleared, so the answer for an object is fixed: kept here by
 * identity (Layer per layer type; Identifier per glint flag), filled from vanilla's own lookups. Cleared at resource reload (new
 * Layer objects). Render thread only; other threads take vanilla's path.
 */
public final class EquipmentLayerMemo {
   public static volatile boolean enabled = true;

   private static final IdentityHashMap<Object, Identifier[]> TEXTURE = new IdentityHashMap<>();
   private static final IdentityHashMap<Identifier, RenderType> CUTOUT = new IdentityHashMap<>();
   private static final IdentityHashMap<Identifier, RenderType> CUTOUT_GLINT = new IdentityHashMap<>();

   public static long hits;
   public static long misses;

   public interface KeyAccess {
      Object aeterna$layer();

      Enum<?> aeterna$layerType();
   }

   private EquipmentLayerMemo() {
   }

   @SuppressWarnings({"unchecked", "rawtypes"})
   public static Object texture(Function lookup, Object key) {
      if (!enabled || !Minecraft.getInstance().isSameThread()) {
         return lookup.apply(key);
      }
      KeyAccess k = (KeyAccess)key;
      Object layer = k.aeterna$layer();
      int type = k.aeterna$layerType().ordinal();
      Identifier[] byType = TEXTURE.get(layer);
      if (byType != null && type < byType.length && byType[type] != null) {
         hits++;
         return byType[type];
      }
      misses++;
      Identifier id = (Identifier)lookup.apply(key);
      if (byType == null || type >= byType.length) {
         Identifier[] grown = new Identifier[Math.max(type + 1, k.aeterna$layerType().getDeclaringClass().getEnumConstants().length)];
         if (byType != null) {
            System.arraycopy(byType, 0, grown, 0, byType.length);
         }
         byType = grown;
         TEXTURE.put(layer, byType);
      }
      byType[type] = id;
      return id;
   }

   public static RenderType cutout(Identifier id, boolean glint) {
      if (!enabled || !Minecraft.getInstance().isSameThread()) {
         return glint ? RenderTypes.armorCutoutNoCullGlint(id) : RenderTypes.armorCutoutNoCull(id);
      }
      IdentityHashMap<Identifier, RenderType> map = glint ? CUTOUT_GLINT : CUTOUT;
      RenderType rt = map.get(id);
      if (rt == null) {
         misses++;
         rt = glint ? RenderTypes.armorCutoutNoCullGlint(id) : RenderTypes.armorCutoutNoCull(id);
         map.put(id, rt);
      } else {
         hits++;
      }
      return rt;
   }

   public static void clear() {
      TEXTURE.clear();
      CUTOUT.clear();
      CUTOUT_GLINT.clear();
   }

   public static final String[] COUNTERS = {"hits", "misses"};

   public static long[] counters() {
      return new long[] {hits, misses};
   }

   public static String line() {
      return "Equip memo " + (enabled ? "on" : "off") + " hits " + hits + " misses " + misses + " layers " + TEXTURE.size();
   }
}
