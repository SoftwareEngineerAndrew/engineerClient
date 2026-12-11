package com.engineerclient.dungeon;

// Per-entity Ghost Mobs state (EntityGhostStateMixin), client thread only. Ticks are GhostMobs' own client tick counter.
public interface GhostState {
   int ec$ghostHeardTick();

   boolean ec$ghostHeardFar();

   int ec$ghostNearSince();

   boolean ec$ghost();

   void ec$ghostHeard(int tick, boolean far);

   void ec$ghostSetNearSince(int tick);

   void ec$ghostSet(boolean ghost);
}
