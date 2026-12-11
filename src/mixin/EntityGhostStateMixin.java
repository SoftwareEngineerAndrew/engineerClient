package com.engineerclient.mixin;

import com.engineerclient.dungeon.GhostState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Ghost Mobs (GhostMobs.kt): this entity object's server packet history since its AddEntity, dwell start, and the verdict
@Mixin(Entity.class)
public abstract class EntityGhostStateMixin implements GhostState {
   @Unique private boolean ec$ghost;
   @Unique private int ec$lastKind = -1;
   @Unique private int ec$packets;
   @Unique private int ec$kinds;
   // -1 = never stamped (loaded before EC saw its AddEntity): never judged
   @Unique private int ec$firstTick = -1;
   @Unique private int ec$heardTick = -1;
   @Unique private int ec$dwellSince = -1;

   @Override public boolean ec$ghost() { return this.ec$ghost; }
   @Override public int ec$ghostLastKind() { return this.ec$lastKind; }
   @Override public int ec$ghostPackets() { return this.ec$packets; }
   @Override public int ec$ghostKinds() { return this.ec$kinds; }
   @Override public int ec$ghostFirstTick() { return this.ec$firstTick; }
   @Override public int ec$ghostHeardTick() { return this.ec$heardTick; }
   @Override public int ec$ghostDwellSince() { return this.ec$dwellSince; }

   @Override
   public void ec$ghostHeard(int tick, int kind) {
      if (this.ec$firstTick < 0) this.ec$firstTick = tick;
      this.ec$lastKind = kind;
      this.ec$packets++;
      this.ec$kinds |= 1 << kind;
      this.ec$heardTick = tick;
   }

   @Override public void ec$ghostSetDwellSince(int tick) { this.ec$dwellSince = tick; }
   @Override public void ec$ghostSet(boolean ghost) { this.ec$ghost = ghost; }
}
