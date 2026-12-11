package com.engineerclient.mixin;

import com.engineerclient.dungeon.GhostState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Ghost Mobs (GhostMobs.kt): when the server last spoke about this entity, whether I was far then, and the verdict
@Mixin(Entity.class)
public abstract class EntityGhostStateMixin implements GhostState {
   // -1 = never stamped (loaded before EC saw it): never judged
   @Unique private int ec$heardTick = -1;
   @Unique private boolean ec$heardFar;
   @Unique private int ec$nearSince = -1;
   @Unique private boolean ec$ghost;
   @Unique private int ec$lastKind = -1;
   @Unique private int ec$packets;
   @Unique private int ec$kinds;
   @Unique private int ec$firstTick = -1;

   @Override public int ec$ghostHeardTick() { return this.ec$heardTick; }
   @Override public boolean ec$ghostHeardFar() { return this.ec$heardFar; }
   @Override public int ec$ghostNearSince() { return this.ec$nearSince; }
   @Override public boolean ec$ghost() { return this.ec$ghost; }

   @Override public int ec$ghostLastKind() { return this.ec$lastKind; }
   @Override public int ec$ghostPackets() { return this.ec$packets; }
   @Override public int ec$ghostKinds() { return this.ec$kinds; }
   @Override public int ec$ghostFirstTick() { return this.ec$firstTick; }

   @Override
   public void ec$ghostHeard(int tick, boolean far, int kind) {
      if (this.ec$firstTick < 0) this.ec$firstTick = tick;
      this.ec$lastKind = kind;
      this.ec$packets++;
      this.ec$kinds |= 1 << kind;
      this.ec$heardTick = tick;
      this.ec$heardFar = far;
      this.ec$nearSince = -1;
   }

   @Override public void ec$ghostSetNearSince(int tick) { this.ec$nearSince = tick; }
   @Override public void ec$ghostSet(boolean ghost) { this.ec$ghost = ghost; }
}
