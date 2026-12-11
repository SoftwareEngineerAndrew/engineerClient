package com.engineerclient.render;

import net.minecraft.world.entity.Entity;

/**
 * Visibility's entity hides (orbs, falling blocks, lightning, coin / bone-meal items, bone shield, weaver, tentacle, fairy) as
 * draw-time hides. They used to entity.remove(DISCARDED) the entity from the client level, which also took it out of
 * everything gameplay reads: falling blocks and non-marker armor stands are crosshair-pickable, so a click vanilla lands on them
 * went to the entity behind (a different entity id in the attack / interact packet). AGENTS.md "Server Invisibility": the entity
 * stays in the level exactly as vanilla has it; the reason recorded at the same packet event as before is checked against the
 * live setting in EntityVisibilityBridge.shouldHideByEngineerClient, so turning a hide off shows the entity again.
 */
public final class VisHide {
   public static final int ORB = 1;
   public static final int FALLING_BLOCK = 1 << 1;
   public static final int LIGHTNING = 1 << 2;
   public static final int TALISMAN_COIN = 1 << 3;
   public static final int ARCHER_BONE_MEAL = 1 << 4;
   public static final int BONE_SHIELD = 1 << 5;
   public static final int SOUL_WEAVER = 1 << 6;
   public static final int TENTACLE = 1 << 7;
   public static final int HEALER_FAIRY = 1 << 8;

   public static long marked;

   private VisHide() {
   }

   public interface Holder {
      int ec$visHide();

      void ec$visHideAdd(int reasons);
   }

   public static void mark(Entity entity, int reason) {
      ((Holder)entity).ec$visHideAdd(reason);
      marked++;
   }

   /** The entity's recorded reasons that a live setting currently hides. */
   public static boolean hidden(Entity entity, int liveMask) {
      return (((Holder)entity).ec$visHide() & liveMask) != 0;
   }
}
