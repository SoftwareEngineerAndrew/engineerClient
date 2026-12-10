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

   // NON_VISUAL: components a model can't read outside a decision node
   public static final Predicate<DataComponentType<?>> NON_VISUAL = type -> isNonVisualComponent(type, false);
   private static final Predicate<DataComponentType<?>> NON_VISUAL_KEEP_CUSTOM = type -> isNonVisualComponent(type, true);
   private static final Predicate<DataComponentType<?>> IGNORE_NOTHING = type -> false;

   private static Predicate<DataComponentType<?>> ignoreFor(boolean includeCustomData) {
      return includeCustomData ? NON_VISUAL_KEEP_CUSTOM : NON_VISUAL;
   }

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
      if (GuiWaveStats.itemModelInputs) {
         return getOrResolveClassified(mc, entity, level, stack, seed);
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

   private static final Object[] WALK = new Object[io.github.aeterna.ItemModelInputs.MAX_DEPTH];
   private static @Nullable TrackingItemStackRenderState shadowScratch;
   private static int shadowLogs;

   private static @Nullable TrackingItemStackRenderState getOrResolveClassified(
      Minecraft mc, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      Identifier modelId = com.engineerclient.render.ItemModels.of(stack);
      if (modelId == null) {
         return null;
      }
      net.minecraft.client.resources.model.ModelManager models = mc.getModelManager();
      net.minecraft.client.renderer.item.ItemModel root = models.getItemModel(modelId);
      byte cls = io.github.aeterna.ItemModelInputs.classOf(modelId, root);
      if (cls == io.github.aeterna.ItemModelInputs.UNCACHEABLE) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
         return null;
      }
      net.minecraft.client.multiplayer.ClientLevel clientLevel = level instanceof net.minecraft.client.multiplayer.ClientLevel cl ? cl : null;
      int depth = 0;
      int pathHash = 0;
      if (cls == io.github.aeterna.ItemModelInputs.PATH) {
         depth = io.github.aeterna.ItemModelInputs.walk(root, stack, clientLevel, entity, seed, WALK);
         if (depth < 0) {
            java.util.Arrays.fill(WALK, null);
            GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
            return null;
         }
         if (!io.github.aeterna.ItemModelInputs.stackOnlyLeaf((net.minecraft.client.renderer.item.ItemModel)WALK[depth - 1])) {
            // the chosen leaf reads more than the stack: resolve from this walk (properties evaluated once), never cached
            GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
            TrackingItemStackRenderState fresh = new TrackingItemStackRenderState();
            io.github.aeterna.ItemModelInputs.resolveFromWalk(mc.getItemModelResolver(), models.getItemProperties(modelId).oversizedInGui(), fresh, stack,
               clientLevel, entity, seed, WALK, depth);
            java.util.Arrays.fill(WALK, 0, depth, null);
            misses++;
            return fresh;
         }
         pathHash = io.github.aeterna.ItemModelInputs.pathHash(WALK, depth);
         GuiWaveStats.inc(GuiWaveStats.ITEM_KEY_DYNAMIC);
      }
      try {
         return lookupClassified(mc, models, modelId, entity, clientLevel, stack, seed, depth, pathHash);
      } finally {
         if (depth > 0) {
            java.util.Arrays.fill(WALK, 0, depth, null);
         }
      }
   }

   private static @Nullable TrackingItemStackRenderState lookupClassified(
      Minecraft mc, net.minecraft.client.resources.model.ModelManager models, Identifier modelId, @Nullable LivingEntity entity,
      net.minecraft.client.multiplayer.@Nullable ClientLevel level, ItemStack stack, int seed, int depth, int pathHash
   ) {
      Item item = stack.getItem();
      DataComponentMap comps = stack.getComponents();
      int version = versionOf(comps);
      boolean hasEntity = entity != null;
      InstanceEntry inst = INSTANCE_CACHE.get(stack);
      if (inst != null) {
         boolean same = version >= 0 ? inst.version == version && inst.item == item && inst.components == comps
            : inst.snapshot != null && ItemStack.isSameItemSameComponents(stack, inst.snapshot);
         if (same) {
            TrackingItemStackRenderState hit = inst.find(seed, hasEntity, WALK, depth);
            if (hit != null) {
               hits++;
               shadow(mc, entity, level, stack, seed, hit, modelId);
               return hit;
            }
         } else {
            inst = null;
         }
      }
      if (inst == null && !isProfileReady(stack, mc)) {
         return null;
      }
      // decision inputs are in the path, leaves are stack-only: components a leaf can't read never enter the key
      boolean customData = customDataPicksModel();
      int hash = visualHash(stack, customData);
      LOOKUP_KEY.set(hash, seed, hasEntity, customData, stack, WALK, depth, pathHash);
      TrackingItemStackRenderState shared = SHARED_CACHE.get(LOOKUP_KEY);
      LOOKUP_KEY.set(0, 0, false, false, ItemStack.EMPTY);
      if (shared != null) {
         hits++;
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, shared, WALK, depth);
         shadow(mc, entity, level, stack, seed, shared, modelId);
         return shared;
      }
      if (depth > 0) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_DYNAMIC_MISS);
      }
      TrackingItemStackRenderState resolved = new TrackingItemStackRenderState();
      if (depth > 0) {
         io.github.aeterna.ItemModelInputs.resolveFromWalk(mc.getItemModelResolver(), models.getItemProperties(modelId).oversizedInGui(), resolved, stack,
            level, entity, seed, WALK, depth);
      } else {
         mc.getItemModelResolver().updateForTopItem(resolved, stack, ItemDisplayContext.GUI, level, entity, seed);
      }
      misses++;
      if (!resolved.isOversizedInGui()) {
         ItemStack snap = stack.copyWithCount(1);
         Object[] path = depth > 0 ? java.util.Arrays.copyOf(WALK, depth) : null;
         SHARED_CACHE.put(new Key(hash, seed, hasEntity, customData, snap, path, depth, pathHash), resolved);
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, resolved, WALK, depth);
      }
      return resolved;
   }

   // debug: evaluates the model's properties a second time (compass / clock wobble advances twice per frame while on)
   private static void shadow(
      Minecraft mc, @Nullable LivingEntity entity, net.minecraft.client.multiplayer.@Nullable ClientLevel level, ItemStack stack, int seed,
      TrackingItemStackRenderState cached, Identifier modelId
   ) {
      if (!GuiWaveStats.itemCacheShadow) {
         return;
      }
      GuiWaveStats.inc(GuiWaveStats.ITEM_SHADOW_CHECKS);
      TrackingItemStackRenderState s = shadowScratch;
      if (s == null) {
         s = new TrackingItemStackRenderState();
         shadowScratch = s;
      }
      mc.getItemModelResolver().updateForTopItem(s, stack, ItemDisplayContext.GUI, level, entity, seed);
      if (!io.github.aeterna.ItemModelMemo.sameResolution(cached, s) || !cached.getModelIdentity().equals(s.getModelIdentity())) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_SHADOW_MISMATCH);
         if (shadowLogs++ < 64) {
            Aeterna.LOG.warn("[GUI][ITEM_CACHE_SHADOW] mismatch model={} item={} count={} seed={} entity={}", modelId, stack.getItem(), stack.getCount(), seed,
               entity != null);
         }
      }
      s.clear();
   }

   // Pack Disabler and Custom Textures pick the model from custom_data id, before vanilla's model tree reads anything
   private static boolean customDataPicksModel() {
      return com.engineerclient.render.PackDisabler.getActive() || com.engineerclient.render.CustomTextures.getActive();
   }

   private static boolean shouldIncludeCustomData(Minecraft mc) {
      if (customDataPicksModel()) {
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

   // HUD hotbar key term; with model inputs on, decisionsReadNonVisual (derived at reload) replaces the async pack text scan
   public static int visualFingerprint(ItemStack stack) {
      if (GuiWaveStats.itemModelInputs) {
         if (!io.github.aeterna.ItemModelInputs.decisionsReadNonVisual) {
            return visualHash(stack, customDataPicksModel());
         }
         if (stack.getComponents() instanceof ComponentVersionHolder holder) {
            return 31 * visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), IGNORE_NOTHING) + System.identityHashCode(holder.aeterna$prototypeMap());
         }
         return ItemStack.hashItemAndComponents(stack);
      }
      return visualHash(stack, customDataAffectsModels || customDataPicksModel());
   }

   private static int visualHash(ItemStack stack, boolean includeCustomData) {
      if (stack.getComponents() instanceof ComponentVersionHolder holder) {
         DataComponentMap proto = holder.aeterna$prototypeMap();
         int h = visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), ignoreFor(includeCustomData));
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
         return sameVisualPatch(ha.aeterna$patchMap(), hb.aeterna$patchMap(), ignoreFor(includeCustomData));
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
      recordInstance(stack, existing, item, comps, version, seed, hasEntity, state, null, 0);
   }

   private static void recordInstance(
      ItemStack stack,
      @Nullable InstanceEntry existing,
      Item item,
      DataComponentMap comps,
      int version,
      int seed,
      boolean hasEntity,
      TrackingItemStackRenderState state,
      Object @Nullable [] path,
      int depth
   ) {
      Object[] own = depth > 0 && path != null ? java.util.Arrays.copyOf(path, depth) : null;
      if (existing != null) {
         existing.store(seed, hasEntity, state, own, depth);
         return;
      }
      ItemStack snap = version < 0 ? stack.copyWithCount(1) : null;
      InstanceEntry entry = new InstanceEntry(item, comps, version, snap);
      entry.store(seed, hasEntity, state, own, depth);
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

   // 2 slots: hotbar (entity=player, seed=slot) + mod HUD (entity=null, seed=0) both hit O(1), no SHARED_CACHE ping-pong.
   // Each slot also holds the decision path it was resolved for (depth 0 = none).
   public static final class InstanceEntry {
      final Item item;
      final DataComponentMap components;
      final int version;
      final @Nullable ItemStack snapshot;
      int seed0;
      boolean hasEntity0;
      @Nullable TrackingItemStackRenderState state0;
      Object @Nullable [] path0;
      int depth0;
      int seed1;
      boolean hasEntity1;
      @Nullable TrackingItemStackRenderState state1;
      Object @Nullable [] path1;
      int depth1;
      boolean nextSlot;

      public InstanceEntry(Item item, DataComponentMap components, int version, @Nullable ItemStack snapshot) {
         this.item = item;
         this.components = components;
         this.version = version;
         this.snapshot = snapshot;
      }

      public @Nullable TrackingItemStackRenderState find(int seed, boolean hasEntity) {
         return this.find(seed, hasEntity, null, 0);
      }

      public @Nullable TrackingItemStackRenderState find(int seed, boolean hasEntity, Object @Nullable [] path, int depth) {
         if (this.state0 != null && this.seed0 == seed && this.hasEntity0 == hasEntity && samePath(this.path0, this.depth0, path, depth)) {
            return this.state0;
         }
         if (this.state1 != null && this.seed1 == seed && this.hasEntity1 == hasEntity && samePath(this.path1, this.depth1, path, depth)) {
            return this.state1;
         }
         return null;
      }

      public void store(int seed, boolean hasEntity, TrackingItemStackRenderState state) {
         this.store(seed, hasEntity, state, null, 0);
      }

      public void store(int seed, boolean hasEntity, TrackingItemStackRenderState state, Object @Nullable [] path, int depth) {
         if (this.state0 == null || (this.seed0 == seed && this.hasEntity0 == hasEntity)) {
            this.set0(seed, hasEntity, state, path, depth);
            return;
         }
         if (this.state1 == null || (this.seed1 == seed && this.hasEntity1 == hasEntity)) {
            this.set1(seed, hasEntity, state, path, depth);
            return;
         }
         if (!this.nextSlot) {
            this.set0(seed, hasEntity, state, path, depth);
         } else {
            this.set1(seed, hasEntity, state, path, depth);
         }
         this.nextSlot = !this.nextSlot;
      }

      private void set0(int seed, boolean hasEntity, TrackingItemStackRenderState state, Object @Nullable [] path, int depth) {
         this.seed0 = seed;
         this.hasEntity0 = hasEntity;
         this.state0 = state;
         this.path0 = path;
         this.depth0 = depth;
      }

      private void set1(int seed, boolean hasEntity, TrackingItemStackRenderState state, Object @Nullable [] path, int depth) {
         this.seed1 = seed;
         this.hasEntity1 = hasEntity;
         this.state1 = state;
         this.path1 = path;
         this.depth1 = depth;
      }
   }

   // decision paths compare by node identity; depth 0 = no decision node on either side
   static boolean samePath(Object @Nullable [] a, int depthA, Object @Nullable [] b, int depthB) {
      if (depthA != depthB) {
         return false;
      }
      if (depthA == 0) {
         return true;
      }
      if (a == null || b == null) {
         return false;
      }
      for (int i = 0; i < depthA; i++) {
         if (a[i] != b[i]) {
            return false;
         }
      }
      return true;
   }

   private static final class Key {
      int hash;
      int seed;
      boolean hasEntity;
      boolean includeCustomData;
      ItemStack stack;
      Object @Nullable [] path;
      int depth;
      int pathHash;

      Key(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) {
         this(hash, seed, hasEntity, includeCustomData, stack, null, 0, 0);
      }

      Key(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack, Object @Nullable [] path, int depth, int pathHash) {
         this.set(hash, seed, hasEntity, includeCustomData, stack, path, depth, pathHash);
      }

      void set(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack) {
         this.set(hash, seed, hasEntity, includeCustomData, stack, null, 0, 0);
      }

      void set(int hash, int seed, boolean hasEntity, boolean includeCustomData, ItemStack stack, Object @Nullable [] path, int depth, int pathHash) {
         this.hash = hash;
         this.seed = seed;
         this.hasEntity = hasEntity;
         this.includeCustomData = includeCustomData;
         this.stack = stack;
         this.path = path;
         this.depth = depth;
         this.pathHash = pathHash;
      }

      @Override
      public int hashCode() {
         int h = 31 * this.hash + this.seed;
         h = 31 * h + (this.hasEntity ? 1 : 0);
         return this.depth == 0 ? h : 31 * h + this.pathHash;
      }

      @Override
      public boolean equals(Object obj) {
         return obj instanceof Key o
            && this.hash == o.hash
            && this.seed == o.seed
            && this.hasEntity == o.hasEntity
            && this.includeCustomData == o.includeCustomData
            && this.pathHash == o.pathHash
            && samePath(this.path, this.depth, o.path, o.depth)
            && sameVisualItem(this.stack, o.stack, this.includeCustomData);
      }
   }
}
