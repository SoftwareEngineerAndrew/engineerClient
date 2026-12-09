package io.github.aeterna.culling;

import io.github.aeterna.mixin.ArmorStandDimensionsAccessor;
import net.minecraft.world.entity.EntityTypes;

/**
 * Visible armor stand heights for line-of-sight rays, derived from vanilla's own dimensions instead of literals
 * (were 1.975 / 0.9875): normal = EntityTypes.ARMOR_STAND, small = ArmorStand.BABY_DIMENSIONS. Marker stands report a 0x0 box,
 * so the non-marker size is what is actually drawn (e.g. buried Fel heads).
 */
public final class ArmorStandHeights {
   private ArmorStandHeights() {}

   private static float normal = Float.NaN;
   private static float small = Float.NaN;
   private static float normalWidth = Float.NaN;
   private static float smallWidth = Float.NaN;

   /** Drawn stand width (vanilla dimensions; was the literal 0.5 in the old ray path, B7). */
   public static float width(boolean isSmall) {
      if (normalWidth != normalWidth) {
         normalWidth = EntityTypes.ARMOR_STAND.getDimensions().width();
         smallWidth = ArmorStandDimensionsAccessor.aeterna$babyDimensions().width();
      }
      return isSmall ? smallWidth : normalWidth;
   }

   public static float visualHeight(boolean isSmall) {
      if (normal != normal) {
         normal = EntityTypes.ARMOR_STAND.getDimensions().height();
         small = ArmorStandDimensionsAccessor.aeterna$babyDimensions().height();
      }
      return isSmall ? small : normal;
   }

   public static float normal() {
      visualHeight(false);
      return normal;
   }

   public static float small() {
      visualHeight(false);
      return small;
   }
}
