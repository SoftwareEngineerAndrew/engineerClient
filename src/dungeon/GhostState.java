package com.engineerclient.dungeon;

// Per-entity Ghost Mobs state (EntityGhostStateMixin), client thread only. Ticks are GhostMobs' own client tick counter.
public interface GhostState {
   int ec$ghostHeardTick();

   boolean ec$ghostHeardFar();

   int ec$ghostNearSince();

   boolean ec$ghost();

   // packet history for the entity dump (EntityDump): last packet kind (GhostMobs.KIND_*), count, mask of kinds seen, first tick
   int ec$ghostLastKind();

   int ec$ghostPackets();

   int ec$ghostKinds();

   int ec$ghostFirstTick();

   void ec$ghostHeard(int tick, boolean far, int kind);

   void ec$ghostSetNearSince(int tick);

   void ec$ghostSet(boolean ghost);
}
