package io.github.aeterna;

import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Vanilla copies every worn and held stack into the render state on every extract (HumanoidMobRenderer.getEquipmentIfRenderable,
 * ArmedEntityRenderState.extractArmedEntityRenderState): up to six ItemStack copies per humanoid / armor stand per frame, all garbage
 * the next frame (prof R1: about 4.7 MB/s). On a re-extracted live state (RenderStateCache.appearanceCaching) last frame's copy is
 * handed back when a fresh copy would be identical to it: the source is the same object with the same count, component version
 * (every component mutator bumps it) and pop time, and the copy itself was not touched since (its own version and count). Anything
 * else copies exactly as vanilla. Zero allocation on a hit; the memo is allocated once per state object.
 */
public final class EquipmentCopies {
   public static final int HEAD = 0;
   public static final int CHEST = 1;
   public static final int LEGS = 2;
   public static final int FEET = 3;
   public static final int LEFT_HAND = 4;
   public static final int RIGHT_HAND = 5;
   static final int SLOTS = 6;

   public static long hits;
   public static long misses;
   // HumanoidEquipmentCopyMixin: the state extractHumanoidRenderState is filling (render thread; read only inside that call)
   public static @Nullable HumanoidRenderState extractingHumanoid;

   private EquipmentCopies() {
   }

   public interface Holder {
      @Nullable Memo aeterna$copyMemo();

      void aeterna$setCopyMemo(Memo memo);
   }

   public static final class Memo {
      final @Nullable ItemStack[] source = new ItemStack[SLOTS];
      final @Nullable ItemStack[] copy = new ItemStack[SLOTS];
      final int[] sourceVersion = new int[SLOTS];
      final int[] copyVersion = new int[SLOTS];
      final int[] count = new int[SLOTS];
      final int[] popTime = new int[SLOTS];
   }

   public static int armorSlot(EquipmentSlot slot) {
      return switch (slot) {
         case HEAD -> HEAD;
         case CHEST -> CHEST;
         case LEGS -> LEGS;
         case FEET -> FEET;
         default -> -1;
      };
   }

   /** {@code live.copy()}, or this state's copy of it from last frame when a fresh copy would be identical. */
   public static ItemStack copy(@Nullable Object state, int slot, ItemStack live) {
      if (slot < 0 || live.isEmpty() || !(state instanceof Holder h) || !RenderStateCache.appearanceCaching()) {
         return live.copy();
      }
      Memo m = h.aeterna$copyMemo();
      if (m == null) {
         m = new Memo();
         h.aeterna$setCopyMemo(m);
      }
      return memoCopy(m, slot, live);
   }

   // ungated (tests run without the engine's config)
   static ItemStack memoCopy(Memo m, int slot, ItemStack live) {
      ItemStack prev = m.copy[slot];
      int version = ItemRoots.componentVersion(live);
      int count = live.getCount();
      int pop = live.getPopTime();
      if (prev != null && reusable(live == m.source[slot], version, m.sourceVersion[slot], count, m.count[slot], pop, m.popTime[slot],
            ItemRoots.componentVersion(prev), m.copyVersion[slot], prev.getCount())) {
         hits++;
         return prev;
      }
      misses++;
      ItemStack c = live.copy();
      m.source[slot] = live;
      m.copy[slot] = c;
      m.sourceVersion[slot] = version;
      m.copyVersion[slot] = ItemRoots.componentVersion(c);
      m.count[slot] = count;
      m.popTime[slot] = pop;
      return c;
   }

   // Pure, pinned by EquipmentCopiesTest. -1 = an untracked component map: never reused.
   static boolean reusable(boolean sameSource, int version, int recordedVersion, int count, int recordedCount, int pop, int recordedPop,
         int copyVersion, int recordedCopyVersion, int copyCount) {
      return sameSource && version != -1 && version == recordedVersion && count == recordedCount && pop == recordedPop
         && copyVersion != -1 && copyVersion == recordedCopyVersion && copyCount == recordedCount;
   }
}
