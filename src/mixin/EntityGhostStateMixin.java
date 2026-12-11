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

   @Override public int ec$ghostHeardTick() { return this.ec$heardTick; }
   @Override public boolean ec$ghostHeardFar() { return this.ec$heardFar; }
   @Override public int ec$ghostNearSince() { return this.ec$nearSince; }
   @Override public boolean ec$ghost() { return this.ec$ghost; }

   @Override
   public void ec$ghostHeard(int tick, boolean far) {
      this.ec$heardTick = tick;
      this.ec$heardFar = far;
      this.ec$nearSince = -1;
   }

   @Override public void ec$ghostSetNearSince(int tick) { this.ec$nearSince = tick; }
   @Override public void ec$ghostSet(boolean ghost) { this.ec$ghost = ghost; }
}
