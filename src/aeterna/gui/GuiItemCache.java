package io.github.aeterna.gui;

import io.github.aeterna.Aeterna;
import io.github.aeterna.ComponentVersionHolder;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import java.io.BufferedReader;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Util;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// caches TrackingItemStackRenderState so GUI/HUD items skip ItemModelResolver.updateForTopItem per frame
public final class GuiItemCache {
   private static final int MAX_SHARED_ENTRIES = 512;
   private static final WeakHashMap<ItemStack, InstanceEntry> INSTANCE_CACHE = new WeakHashMap<>(256);
   private static final LinkedHashMap<Key, TrackingItemStackRenderState> SHARED_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<Key, TrackingItemStackRenderState> eldest) {
         return this.size() > MAX_SHARED_ENTRIES;
      }
   };

   private static final Key LOOKUP_KEY = new Key(0, 0, false, false, ItemStack.EMPTY);
   private static final AtomicBoolean CUSTOM_DATA_SCAN_STARTED = new AtomicBoolean();
   private static volatile boolean customDataAffectsModels;
   private static volatile boolean customDataNeedsCacheClear;

   public static long hits;
   public static long misses;

   private GuiItemCache() {
   }

   public static void clear() {
      INSTANCE_CACHE.clear();
      SHARED_CACHE.clear();
      LOOKUP_KEY.set(0, 0, false, false, ItemStack.EMPTY);
      CUSTOM_DATA_SCAN_STARTED.set(false);
      customDataAffectsModels = false;
      customDataNeedsCacheClear = false;
   }

   public static @Nullable TrackingItemStackRenderState getOrResolve(
      Minecraft mc, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      if (!Aeterna.enabled || !Aeterna.guiItemCache || stack.isEmpty()) {
         return null;
      }
      if (customDataNeedsCacheClear) {
         customDataNeedsCacheClear = false;
         INSTANCE_CACHE.clear();
         SHARED_CACHE.clear();
      }
      if (!isCacheable(stack, mc, entity)) {
         return null;
      }

      Item item = stack.getItem();
      DataComponentMap comps = stack.getComponents();
      int version = versionOf(comps);
      boolean hasEntity = entity != null;

      InstanceEntry inst = INSTANCE_CACHE.get(stack);
      if (inst != null) {
         if (version >= 0 && inst.version == version && inst.item == item && inst.components == comps) {
            TrackingItemStackRenderState hit = inst.find(seed, hasEntity);
            if (hit != null) {
               hits++;
               return hit;
            }
         } else if (version < 0 && inst.snapshot != null && ItemStack.isSameItemSameComponents(stack, inst.snapshot)) {
            TrackingItemStackRenderState hit = inst.find(seed, hasEntity);
            if (hit != null) {
               hits++;
               return hit;
            }
         } else {
            inst = null;
         }
      }

      if (inst == null && !isProfileReady(stack, mc)) {
         return null;
      }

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
      // Cache resolved item layers even for foil / Polydium-baked animated sprites (clocks/compasses/active-use items
      // are already excluded by isCacheable(); foil & sprite animation run later in GuiRenderer, not updateForTopItem).
      if (!resolved.isOversizedInGui()) {
         ItemStack snap = stack.copyWithCount(1);
         SHARED_CACHE.put(new Key(hash, seed, hasEntity, includeCustomData, snap), resolved);
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, resolved);
      }
      return resolved;
   }

   // Pack Disabler and Custom Textures pick the look from custom_data id
   private static boolean shouldIncludeCustomData(Minecraft mc) {
      if (com.engineerclient.render.PackDisabler.getActive() || com.engineerclient.render.CustomTextures.getActive()) {
         return true;
      }
      if (CUSTOM_DATA_SCAN_STARTED.compareAndSet(false, true)) {
         ResourceManager rm = mc.getResourceManager();
         CompletableFuture.runAsync(() -> {
            boolean found = false;
            try {
               Map<Identifier, Resource> resources = rm.listResources("items", id -> id.getPath().endsWith(".json"));
               for (Resource res : resources.values()) {
                  if ("vanilla".equals(res.sourcePackId())) {
                     continue;
                  }
                  try (BufferedReader reader = res.openAsReader()) {
                     String line;
                     while ((line = reader.readLine()) != null) {
                        if (line.contains("\"custom_data\"") || line.contains("\"custom_name\"")) {
                           found = true;
                           break;
                        }
                     }
                  }
                  if (found) {
                     break;
                  }
               }
            } catch (Throwable t) {
               Aeterna.LOG.warn("Failed to scan item model definitions for custom_data usage; keeping full component key", t);
               found = true;
            }
            if (found) {
               customDataAffectsModels = true;
               customDataNeedsCacheClear = true;
            }
         }, Util.backgroundExecutor());
      }
      return customDataAffectsModels;
   }

   private static boolean isNonVisualComponent(DataComponentType<?> type, boolean includeCustomData) {
      return type == DataComponents.LORE
         || type == DataComponents.TOOLTIP_DISPLAY
         || type == DataComponents.ATTRIBUTE_MODIFIERS
         || type == DataComponents.CAN_BREAK
         || type == DataComponents.CAN_PLACE_ON
         || type == DataComponents.REPAIR_COST
         || type == DataComponents.MAX_STACK_SIZE
         || type == DataComponents.UNBREAKABLE
         || type == DataComponents.RARITY
         || type == DataComponents.FOOD
         || type == DataComponents.CONSUMABLE
         || type == DataComponents.TOOL
         || type == DataComponents.ENCHANTABLE
         || type == DataComponents.REPAIRABLE
         || type == DataComponents.JUKEBOX_PLAYABLE
         || type == DataComponents.TOOLTIP_STYLE
         || type == DataComponents.VILLAGER_FOOD
         || (!includeCustomData && (type == DataComponents.CUSTOM_DATA || type == DataComponents.CUSTOM_NAME || type == DataComponents.ITEM_NAME));
   }

   public static int visualFingerprint(ItemStack stack) {
      return visualHash(stack, customDataAffectsModels || com.engineerclient.render.PackDisabler.getActive() || com.engineerclient.render.CustomTextures.getActive());
   }

   private static int visualHash(ItemStack stack, boolean includeCustomData) {
      if (stack.getComponents() instanceof ComponentVersionHolder holder) {
         DataComponentMap proto = holder.aeterna$prototypeMap();
         int h = visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), type -> isNonVisualComponent(type, includeCustomData));
         return 31 * h + System.identityHashCode(proto);
      }
      return ItemStack.hashItemAndComponents(stack);
   }

   private static boolean sameVisualItem(ItemStack a, ItemStack b, boolean includeCustomData) {
      if (a.getItem() != b.getItem()) {
         return false;
      }
      if (a.getComponents() instanceof ComponentVersionHolder ha && b.getComponents() instanceof ComponentVersionHolder hb) {
         if (ha.aeterna$prototypeMap() != hb.aeterna$prototypeMap()) {
            return ItemStack.isSameItemSameComponents(a, b);
         }
         return sameVisualPatch(ha.aeterna$patchMap(), hb.aeterna$patchMap(), type -> isNonVisualComponent(type, includeCustomData));
      }
      return ItemStack.isSameItemSameComponents(a, b);
   }

   public static int visualPatchHash(
      Object itemIdentity,
      Reference2ObjectMap<DataComponentType<?>, Object> patch,
      Predicate<DataComponentType<?>> ignore
   ) {
      int h = System.identityHashCode(itemIdentity);
      int patchHash = 0;
      for (Reference2ObjectMap.Entry<DataComponentType<?>, Object> e : Reference2ObjectMaps.fastIterable(patch)) {
         DataComponentType<?> type = e.getKey();
         if (ignore.test(type)) {
            continue;
         }
         patchHash += (System.identityHashCode(type) * 31) ^ Objects.hashCode(e.getValue());
      }
      return 31 * h + patchHash;
   }

   public static boolean sameVisualPatch(
      Reference2ObjectMap<DataComponentType<?>, Object> a,
      Reference2ObjectMap<DataComponentType<?>, Object> b,
      Predicate<DataComponentType<?>> ignore
   ) {
      if (a == b) {
         return true;
      }
      int countA = 0;
      for (Reference2ObjectMap.Entry<DataComponentType<?>, Object> e : Reference2ObjectMaps.fastIterable(a)) {
         DataComponentType<?> type = e.getKey();
         if (ignore.test(type)) {
            continue;
         }
         countA++;
         if (!b.containsKey(type)) {
            return false;
         }
         Object va = e.getValue();
         Object vb = b.get(type);
         if (va != vb && !Objects.equals(va, vb)) {
            return false;
         }
      }
      int countB = 0;
      for (Reference2ObjectMap.Entry<DataComponentType<?>, Object> e : Reference2ObjectMaps.fastIterable(b)) {
         if (!ignore.test(e.getKey())) {
            countB++;
         }
      }
      return countA == countB;
   }

   private static void recordInstance(
      ItemStack stack,
      @Nullable InstanceEntry existing,
      Item item,
      DataComponentMap comps,
      int version,
      int seed,
      boolean hasEntity,
      TrackingItemStackRenderState state
   ) {
      if (existing != null) {
         existing.store(seed, hasEntity, state);
         return;
      }
      ItemStack snap = version < 0 ? stack.copyWithCount(1) : null;
      InstanceEntry entry = new InstanceEntry(item, comps, version, snap);
      entry.store(seed, hasEntity, state);
      INSTANCE_CACHE.put(stack, entry);
   }

   private static int versionOf(DataComponentMap comps) {
      return comps instanceof ComponentVersionHolder holder ? holder.aeterna$componentVersion() : -1;
   }

   private static boolean isCacheable(ItemStack stack, Minecraft mc, @Nullable LivingEntity entity) {
      if (entity != null) {
         if (entity != mc.player) {
            return false;
         }
         if (entity.isUsingItem() && entity.getUseItem() == stack) {
            return false;
         }
         if (stack.getItem() == Items.FISHING_ROD && mc.player.fishing != null) {
            return false;
         }
      }
      Item item = stack.getItem();
      return item != Items.CLOCK && item != Items.COMPASS && item != Items.RECOVERY_COMPASS;
   }

   private static boolean isProfileReady(ItemStack stack, Minecraft mc) {
      ResolvableProfile profile = com.engineerclient.render.PackDisabler.profile(stack, stack.get(DataComponents.PROFILE));
      return profile == null || mc.playerSkinRenderCache().lookup(profile).isDone();
   }

   // 2 slots: hotbar (entity=player, seed=slot) + mod HUD (entity=null, seed=0) both hit O(1), no SHARED_CACHE ping-pong
   public static final class InstanceEntry {
      final Item item;
      final DataComponentMap components;
      final int version;
      final @Nullable ItemStack snapshot;
      int seed0;
      boolean hasEntity0;
      @Nullable TrackingItemStackRenderState state0;
      int seed1;
      boolean hasEntity1;
      @Nullable TrackingItemStackRenderState state1;
      boolean nextSlot;

      public InstanceEntry(Item item, DataComponentMap components, int version, @Nullable ItemStack snapshot) {
         this.item = item;
         this.components = components;
         this.version = version;
         this.snapshot = snapshot;
      }

      public @Nullable TrackingItemStackRenderState find(int seed, boolean hasEntity) {
         if (this.state0 != null && this.seed0 == seed && this.hasEntity0 == hasEntity) {
            return this.state0;
         }
         if (this.state1 != null && this.seed1 == seed && this.hasEntity1 == hasEntity) {
            return this.state1;
         }
         return null;
      }

      public void store(int seed, boolean hasEntity, TrackingItemStackRenderState state) {
         if (this.state0 == null || (this.seed0 == seed && this.hasEntity0 == hasEntity)) {
            this.seed0 = seed;
            this.hasEntity0 = hasEntity;
            this.state0 = state;
            return;
         }
         if (this.state1 == null || (this.seed1 == seed && this.hasEntity1 == hasEntity)) {
            this.seed1 = seed;
            this.hasEntity1 = hasEntity;
            this.state1 = state;
            return;
         }
         if (!this.nextSlot) {
            this.seed0 = seed;
            this.hasEntity0 = hasEntity;
            this.state0 = state;
         } else {
            this.seed1 = seed;
            this.hasEntity1 = hasEntity;
            this.state1 = state;
         }
         this.nextSlot = !this.nextSlot;
      }
   }

   private static final class Key {
      int hash;
      int seed;
      boolean hasEntity;
      boolean includeCustomData;
      ItemStack stack;

      Key(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) {
         this.hash = hash;
         this.seed = seed;
         this.hasEntity = hasEntity;
         this.includeCustomData = includeCustomData;
         this.stack = stack;
      }

      void set(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) {
         this.hash = hash;
         this.seed = seed;
         this.hasEntity = hasEntity;
         this.includeCustomData = includeCustomData;
         this.stack = stack;
      }

      @Override
      public int hashCode() {
         int h = 31 * this.hash + this.seed;
         return 31 * h + (this.hasEntity ? 1 : 0);
      }

      @Override
      public boolean equals(Object obj) {
         return obj instanceof Key o
            && this.hash == o.hash
            && this.seed == o.seed
            && this.hasEntity == o.hasEntity
            && this.includeCustomData == o.includeCustomData
            && sameVisualItem(this.stack, o.stack, this.includeCustomData);
      }
   }
}
