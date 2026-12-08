package io.github.aeterna.gui;

import io.github.aeterna.*;
import it.unimi.dsi.fastutil.objects.*;
import java.io.BufferedReader;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.core.component.*;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Util;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// Caches TrackingItemStackRenderState so GUI/HUD items skip ItemModelResolver.updateForTopItem per frame.
public final class GuiItemCache {
   private static final int MAX_SHARED_ENTRIES = 512;
   private static final WeakHashMap<ItemStack, InstanceEntry> INSTANCE_CACHE = new WeakHashMap<>(256);
   private static final LinkedHashMap<Key, TrackingItemStackRenderState> SHARED_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override protected boolean removeEldestEntry(Map.Entry<Key, TrackingItemStackRenderState> eldest) { return this.size() > MAX_SHARED_ENTRIES; }
   };
   private static final class NonVisual {
      static final ReferenceOpenHashSet<DataComponentType<?>> SET = new ReferenceOpenHashSet<>(new DataComponentType<?>[]{
         DataComponents.LORE, DataComponents.TOOLTIP_DISPLAY, DataComponents.ATTRIBUTE_MODIFIERS, DataComponents.CAN_BREAK,
         DataComponents.CAN_PLACE_ON, DataComponents.REPAIR_COST, DataComponents.MAX_STACK_SIZE, DataComponents.UNBREAKABLE,
         DataComponents.RARITY, DataComponents.FOOD, DataComponents.CONSUMABLE, DataComponents.TOOL, DataComponents.ENCHANTABLE,
         DataComponents.REPAIRABLE, DataComponents.JUKEBOX_PLAYABLE, DataComponents.TOOLTIP_STYLE, DataComponents.VILLAGER_FOOD
      });
   }
   private static final Key LOOKUP_KEY = new Key(0, 0, false, false, null);
   private static final AtomicBoolean CUSTOM_DATA_SCAN_STARTED = new AtomicBoolean();
   private static volatile boolean customDataAffectsModels, customDataNeedsCacheClear;
   public static long hits, misses;

   private GuiItemCache() {}

   public static void clear() {
      INSTANCE_CACHE.clear(); SHARED_CACHE.clear();
      LOOKUP_KEY.set(0, 0, false, false, null);
      CUSTOM_DATA_SCAN_STARTED.set(false);
      customDataAffectsModels = customDataNeedsCacheClear = false;
   }

   public static @Nullable TrackingItemStackRenderState getOrResolve(
      Minecraft mc, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      if (!Aeterna.enabled || !Aeterna.guiItemCache || stack.isEmpty()) return null;
      if (customDataNeedsCacheClear) { customDataNeedsCacheClear = false; INSTANCE_CACHE.clear(); SHARED_CACHE.clear(); }
      if (!isCacheable(stack, mc, entity)) return null;

      Item item = stack.getItem();
      DataComponentMap comps = stack.getComponents();
      int version = comps instanceof ComponentVersionHolder holder ? holder.aeterna$componentVersion() : -1;
      boolean hasEntity = entity != null;

      InstanceEntry inst = INSTANCE_CACHE.get(stack);
      if (inst != null) {
         boolean valid = version >= 0
            ? (inst.version == version && inst.item == item && inst.components == comps)
            : (inst.snapshot != null && ItemStack.isSameItemSameComponents(stack, inst.snapshot));
         if (valid) {
            TrackingItemStackRenderState hit = inst.find(seed, hasEntity);
            if (hit != null) { hits++; return hit; }
         } else {
            inst = null;
         }
      }
      if (inst == null && !isProfileReady(stack, mc)) return null;

      boolean includeCustomData = shouldIncludeCustomData(mc);
      int hash = visualHash(stack, includeCustomData);
      LOOKUP_KEY.set(hash, seed, hasEntity, includeCustomData, stack);
      TrackingItemStackRenderState shared = SHARED_CACHE.get(LOOKUP_KEY);
      if (shared != null) {
         hits++;
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, shared);
         return shared;
      }

      TrackingItemStackRenderState resolved = new TrackingItemStackRenderState();
      mc.getItemModelResolver().updateForTopItem(resolved, stack, ItemDisplayContext.GUI, level, entity, seed);
      misses++;
      if (!resolved.isAnimated()) {
         SHARED_CACHE.put(new Key(hash, seed, hasEntity, includeCustomData, stack.copyWithCount(1)), resolved);
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, resolved);
      }
      return resolved;
   }

   private static boolean shouldIncludeCustomData(Minecraft mc) {
      if (CUSTOM_DATA_SCAN_STARTED.compareAndSet(false, true)) {
         var rm = mc.getResourceManager();
         CompletableFuture.runAsync(() -> {
            boolean found = false;
            try {
               for (Resource res : rm.listResources("items", id -> id.getPath().endsWith(".json")).values()) {
                  if ("vanilla".equals(res.sourcePackId())) continue;
                  try (BufferedReader reader = res.openAsReader()) {
                     for (String line; (line = reader.readLine()) != null;) {
                        if (line.contains("\"custom_data\"") || line.contains("\"custom_name\"")) { found = true; break; }
                     }
                  }
                  if (found) break;
               }
            } catch (Throwable t) {
               Aeterna.LOG.warn("Failed to scan item model definitions for custom_data usage; keeping full component key", t);
               found = true;
            }
            if (found) { customDataAffectsModels = true; customDataNeedsCacheClear = true; }
         }, Util.backgroundExecutor());
      }
      return customDataAffectsModels;
   }

   private static boolean isNonVisualComponent(DataComponentType<?> type, boolean includeCustomData) {
      return NonVisual.SET.contains(type)
         || (!includeCustomData && (type == DataComponents.CUSTOM_DATA || type == DataComponents.CUSTOM_NAME || type == DataComponents.ITEM_NAME));
   }

   private static int visualHash(ItemStack stack, boolean includeCustomData) {
      if (stack.getComponents() instanceof ComponentVersionHolder holder) {
         int h = visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), type -> isNonVisualComponent(type, includeCustomData));
         return 31 * h + System.identityHashCode(holder.aeterna$prototypeMap());
      }
      return ItemStack.hashItemAndComponents(stack);
   }

   private static boolean sameVisualItem(ItemStack a, ItemStack b, boolean includeCustomData) {
      if (a.getItem() != b.getItem()) return false;
      if (a.getComponents() instanceof ComponentVersionHolder ha && b.getComponents() instanceof ComponentVersionHolder hb) {
         return ha.aeterna$prototypeMap() == hb.aeterna$prototypeMap()
            ? sameVisualPatch(ha.aeterna$patchMap(), hb.aeterna$patchMap(), type -> isNonVisualComponent(type, includeCustomData))
            : ItemStack.isSameItemSameComponents(a, b);
      }
      return ItemStack.isSameItemSameComponents(a, b);
   }

   public static int visualPatchHash(
      Object itemIdentity, Reference2ObjectMap<DataComponentType<?>, Object> patch, Predicate<DataComponentType<?>> ignore
   ) {
      int h = System.identityHashCode(itemIdentity), patchHash = 0;
      for (var e : Reference2ObjectMaps.fastIterable(patch)) {
         DataComponentType<?> type = e.getKey();
         if (!ignore.test(type)) patchHash += (System.identityHashCode(type) * 31) ^ Objects.hashCode(e.getValue());
      }
      return 31 * h + patchHash;
   }

   public static boolean sameVisualPatch(
      Reference2ObjectMap<DataComponentType<?>, Object> a, Reference2ObjectMap<DataComponentType<?>, Object> b, Predicate<DataComponentType<?>> ignore
   ) {
      if (a == b) return true;
      int countA = 0, countB = 0;
      for (var e : Reference2ObjectMaps.fastIterable(a)) {
         DataComponentType<?> type = e.getKey();
         if (ignore.test(type)) continue;
         countA++;
         if (!b.containsKey(type) || !Objects.equals(e.getValue(), b.get(type))) return false;
      }
      for (var e : Reference2ObjectMaps.fastIterable(b)) if (!ignore.test(e.getKey())) countB++;
      return countA == countB;
   }

   private static void recordInstance(
      ItemStack stack, @Nullable InstanceEntry existing, Item item, DataComponentMap comps,
      int version, int seed, boolean hasEntity, TrackingItemStackRenderState state
   ) {
      if (existing != null) { existing.store(seed, hasEntity, state); return; }
      InstanceEntry entry = new InstanceEntry(item, comps, version, version < 0 ? stack.copyWithCount(1) : null);
      entry.store(seed, hasEntity, state);
      INSTANCE_CACHE.put(stack, entry);
   }

   private static boolean isCacheable(ItemStack stack, Minecraft mc, @Nullable LivingEntity entity) {
      if (entity != null && (entity != mc.player || (entity.isUsingItem() && entity.getUseItem() == stack)
         || (stack.getItem() == Items.FISHING_ROD && mc.player.fishing != null))) return false;
      Item item = stack.getItem();
      return item != Items.CLOCK && item != Items.COMPASS && item != Items.RECOVERY_COMPASS;
   }

   private static boolean isProfileReady(ItemStack stack, Minecraft mc) {
      ResolvableProfile profile = stack.get(DataComponents.PROFILE);
      return profile == null || mc.playerSkinRenderCache().lookup(profile).isDone();
   }

   public static final class InstanceEntry {
      final Item item;
      final DataComponentMap components;
      final int version;
      final @Nullable ItemStack snapshot;
      int seed0, seed1;
      boolean hasEntity0, hasEntity1, nextSlot;
      @Nullable TrackingItemStackRenderState state0, state1;

      public InstanceEntry(Item item, DataComponentMap components, int version, @Nullable ItemStack snapshot) {
         this.item = item; this.components = components; this.version = version; this.snapshot = snapshot;
      }

      public @Nullable TrackingItemStackRenderState find(int seed, boolean hasEntity) {
         if (this.state0 != null && this.seed0 == seed && this.hasEntity0 == hasEntity) return this.state0;
         if (this.state1 != null && this.seed1 == seed && this.hasEntity1 == hasEntity) return this.state1;
         return null;
      }

      public void store(int seed, boolean hasEntity, TrackingItemStackRenderState state) {
         if (this.state0 == null || (this.seed0 == seed && this.hasEntity0 == hasEntity)) {
            this.seed0 = seed; this.hasEntity0 = hasEntity; this.state0 = state;
         } else if (this.state1 == null || (this.seed1 == seed && this.hasEntity1 == hasEntity)) {
            this.seed1 = seed; this.hasEntity1 = hasEntity; this.state1 = state;
         } else {
            if (!this.nextSlot) { this.seed0 = seed; this.hasEntity0 = hasEntity; this.state0 = state; }
            else { this.seed1 = seed; this.hasEntity1 = hasEntity; this.state1 = state; }
            this.nextSlot = !this.nextSlot;
         }
      }
   }

   private static final class Key {
      int hash, seed;
      boolean hasEntity, includeCustomData;
      ItemStack stack;

      Key(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) { set(hash, seed, hasEntity, includeCustomData, stack); }

      void set(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) {
         this.hash = hash; this.seed = seed; this.hasEntity = hasEntity; this.includeCustomData = includeCustomData; this.stack = stack;
      }

      @Override public int hashCode() { return 31 * (31 * this.hash + this.seed) + (this.hasEntity ? 1 : 0); }

      @Override
      public boolean equals(Object obj) {
         return obj instanceof Key o && this.hash == o.hash && this.seed == o.seed
            && this.hasEntity == o.hasEntity && this.includeCustomData == o.includeCustomData
            && sameVisualItem(this.stack, o.stack, this.includeCustomData);
      }
   }
}
