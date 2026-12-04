package io.github.aeterna.mixin;

import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface EntityAccessor {
   @Accessor("DATA_CUSTOM_NAME")
   static EntityDataAccessor<Optional<Component>> aeterna$dataCustomName() {
      throw new AssertionError();
   }

   @Accessor("DATA_SHARED_FLAGS_ID")
   static EntityDataAccessor<Byte> aeterna$dataSharedFlags() {
      throw new AssertionError();
   }

   @Accessor("DATA_CUSTOM_NAME_VISIBLE")
   static EntityDataAccessor<Boolean> aeterna$dataCustomNameVisible() {
      throw new AssertionError();
   }

   @Accessor("DATA_AIR_SUPPLY_ID")
   static EntityDataAccessor<Integer> aeterna$dataAirSupply() {
      throw new AssertionError();
   }

   @Accessor("DATA_SILENT")
   static EntityDataAccessor<Boolean> aeterna$dataSilent() {
      throw new AssertionError();
   }

   @Accessor("DATA_NO_GRAVITY")
   static EntityDataAccessor<Boolean> aeterna$dataNoGravity() {
      throw new AssertionError();
   }

   @Invoker("shouldRenderAtSqrDistance")
   boolean aeterna$shouldRenderAtSqrDistance(double distanceSq);

   @Invoker("getSharedFlag")
   boolean aeterna$getSharedFlag(int flag);
}
