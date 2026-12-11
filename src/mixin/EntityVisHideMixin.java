package com.engineerclient.mixin;

import com.engineerclient.render.VisHide;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// VisHide: Visibility's hide reasons per entity (set on the client thread at the add / data / equipment event).
@Mixin(Entity.class)
abstract class EntityVisHideMixin implements VisHide.Holder {
   @Unique
   private int ec$visHide;

   @Override
   public int ec$visHide() {
      return this.ec$visHide;
   }

   @Override
   public void ec$visHideAdd(int reasons) {
      this.ec$visHide |= reasons;
   }
}
