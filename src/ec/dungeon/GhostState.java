package com.engineerclient.dungeon;

// Per-entity-object Ghost Mobs state (EntityGhostStateMixin), client thread only. Ticks are GhostMobs' own client tick counter.
// A repeat AddEntity for the same id makes a new object: everything here is "since this object's AddEntity".
public interface GhostState {
   boolean ec$ghost();

   // packet history (EntityDump + the rule): last packet kind (GhostMobs.KIND_*), count, mask of kinds seen, first / last tick
   int ec$ghostLastKind();

   int ec$ghostPackets();

   int ec$ghostKinds();

   int ec$ghostFirstTick();

   int ec$ghostHeardTick();

   // first tick of the current run of ticks with the player inside the dwell distance (-1 = not inside)
   int ec$ghostDwellSince();

   void ec$ghostHeard(int tick, int kind);

   void ec$ghostSetDwellSince(int tick);

   void ec$ghostSet(boolean ghost);
}
