package io.github.aeterna.culling;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Q07: LivingEntityRenderer's culling box grows by 0.5 when the head slot holds a dragon head, so EntityCullPredicate.computeBox
 * asked getItemBySlot(HEAD).is(DRAGON_HEAD) for every living entity on every frame (prof 1210-201252: 37.5% of the 3.83% render
 * samples in EntityCulling.cullsEntity, all in TypedInstance.is: the stack's holder and value are cold memory). ItemStack.item is
 * final, so the answer is fixed for a given stack object: each entity keeps the head stack it last asked about (identity) and the
 * answer. The stack reference is compared, never read, so a hit touches no item memory. A new or changed head stack is a new
 * object (equipment packets and setItemSlot store new stacks), and is asked again.
 */
public final class CullHeadMemo {
   public static volatile boolean enabled = true;

   public static long hits;
   public static long misses;

   /** Per living entity (LivingEntityCullHeadMemoMixin). */
   public interface Holder {
      ItemStack aeterna$cullHead();

      boolean aeterna$cullDragon();

      void aeterna$cullRemember(ItemStack head, boolean dragon);
   }

   private CullHeadMemo() {
   }

   public static boolean dragonHead(LivingEntity e) {
      ItemStack head = e.getItemBySlot(EquipmentSlot.HEAD);
      if (!enabled) {
         return head.is(Items.DRAGON_HEAD);
      }
      Holder h = (Holder)e;
      if (head == h.aeterna$cullHead()) {
         hits++;
         return h.aeterna$cullDragon();
      }
      misses++;
      boolean dragon = head.is(Items.DRAGON_HEAD);
      h.aeterna$cullRemember(head, dragon);
      return dragon;
   }

   public static final String[] COUNTERS = {"hits", "misses"};

   public static long[] counters() {
      return new long[] {hits, misses};
   }
}
