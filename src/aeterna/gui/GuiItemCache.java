package io.github.aeterna.gui;

import io.github.aeterna.Aeterna;
import io.github.aeterna.ComponentVersionHolder;
import io.github.aeterna.ItemModelInputs;
import io.github.aeterna.ItemRoots;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import io.github.aeterna.HeadProfiles;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// caches TrackingItemStackRenderState so GUI/HUD items skip ItemModelResolver.updateForTopItem per frame. The root model is the
// one vanilla resolves with after every mod hook (ItemRoots); shared entries are keyed by it.
public final class GuiItemCache {
   private static final WeakHashMap<ItemStack, InstanceEntry> INSTANCE_CACHE = new WeakHashMap<>(256);
   private static final LinkedHashMap<Key, TrackingItemStackRenderState> SHARED_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<Key, TrackingItemStackRenderState> eldest) {
         if (this.size() > io.github.aeterna.Tunables.guiItemSharedMax) {
            sharedEvictions++;
            return true;
         }
         return false;
      }
   };

   private static final Key LOOKUP_KEY = new Key(0, 0, false, null, ItemStack.EMPTY);
   // stack instance -> the skin lookup its last resolution drew the default skin for (HeadProfiles): vanilla draws it until done
   private static final WeakHashMap<ItemStack, java.util.concurrent.CompletableFuture<?>> HEAD_WAIT = new WeakHashMap<>(16);

   public static long hits;
   public static long misses;
   // resolutions drawn with a skin still loading (not kept) / lookups handed to vanilla while waiting / LRU evictions
   public static long headDeferred;
   public static long headWaits;
   public static long sharedEvictions;
   // largest the shared LRU has been since launch: with no evictions, the working set the cap can be derived from
   public static int sharedPeak;

   // NON_VISUAL: components neither a model (outside a decision node) nor a look-swapping hook reads. custom_data / custom_name /
   // item_name stay visual: pack disablers and retexture mods pick roots and head skins from them.
   public static final Predicate<DataComponentType<?>> NON_VISUAL = GuiItemCache::isNonVisualComponent;
   private static final Predicate<DataComponentType<?>> IGNORE_NOTHING = type -> false;

   private GuiItemCache() {
   }

   public static void clear() {
      INSTANCE_CACHE.clear();
      SHARED_CACHE.clear();
      HEAD_WAIT.clear();
      LOOKUP_KEY.set(0, 0, false, null, ItemStack.EMPTY);
   }

   public static @Nullable TrackingItemStackRenderState getOrResolve(
      Minecraft mc, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      if (!Aeterna.enabled || !Aeterna.guiItemCache) {
         return null;
      }
      return lookup(mc, mc.getItemModelResolver(), entity, level, stack, seed);
   }

   /** getOrResolve past the engine switches; {@code mc} is only read for the legacy (model inputs off) path's player checks. */
   public static @Nullable TrackingItemStackRenderState lookup(
      @Nullable Minecraft mc, ItemModelResolver resolver, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      if (stack.isEmpty()) {
         return null;
      }
      if (GuiWaveStats.itemModelInputs) {
         return getOrResolveClassified(resolver, entity, level, stack, seed);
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

      if (inst == null && headWaiting(stack)) {
         return null;
      }

      ItemRoots.Root root = ItemRoots.of(resolver, stack, ItemDisplayContext.GUI, level, entity, seed);
      ItemStack drawn = root.drawn(stack);
      int hash = visualHash(drawn);
      LOOKUP_KEY.set(hash, seed, hasEntity, root.model, drawn);
      TrackingItemStackRenderState shared = SHARED_CACHE.get(LOOKUP_KEY);
      LOOKUP_KEY.set(0, 0, false, null, ItemStack.EMPTY);
      if (shared != null) {
         hits++;
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, shared);
         return shared;
      }

      TrackingItemStackRenderState resolved = new TrackingItemStackRenderState();
      HeadProfiles.begin();
      java.util.concurrent.CompletableFuture<?> skin;
      try {
         resolver.updateForTopItem(resolved, stack, ItemDisplayContext.GUI, level, entity, seed);
      } finally {
         skin = HeadProfiles.end();
      }
      misses++;
      if (skin != null) {
         return deferHead(stack, skin, resolved);
      }
      // Cache resolved item layers even for foil / Polydium-baked animated sprites (clocks/compasses/active-use items
      // are already excluded by isCacheable(); foil & sprite animation run later in GuiRenderer, not updateForTopItem).
      if (!resolved.isOversizedInGui()) {
         putShared(new Key(hash, seed, hasEntity, root.model, drawn.copyWithCount(1)), resolved);
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, resolved);
      }
      return resolved;
   }

   private static final Object[] WALK = new Object[ItemModelInputs.MAX_DEPTH];
   private static @Nullable TrackingItemStackRenderState shadowScratch;
   private static int shadowLogs;

   private static @Nullable TrackingItemStackRenderState getOrResolveClassified(
      ItemModelResolver resolver, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed
   ) {
      ItemRoots.Root root = ItemRoots.of(resolver, stack, ItemDisplayContext.GUI, level, entity, seed);
      ItemModel model = root.model;
      if (model == null) {
         return null;
      }
      byte cls = ItemModelInputs.classOf(model);
      if (cls == ItemModelInputs.UNCACHEABLE) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
         return null;
      }
      ClientLevel clientLevel = level instanceof ClientLevel cl ? cl : null;
      int depth = 0;
      int pathHash = 0;
      if (cls == ItemModelInputs.PATH) {
         depth = ItemModelInputs.walk(model, root.drawn(stack), clientLevel, entity, seed, WALK);
         if (depth < 0) {
            java.util.Arrays.fill(WALK, null);
            GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
            return null;
         }
         if (!ItemModelInputs.stackOnlyLeaf((ItemModel)WALK[depth - 1])) {
            // the chosen leaf reads more than the stack: resolve from this walk (properties evaluated once), never cached
            GuiWaveStats.inc(GuiWaveStats.ITEM_BYPASS_UNCACHEABLE);
            TrackingItemStackRenderState fresh = new TrackingItemStackRenderState();
            ItemRoots.resolve(resolver, fresh, stack, ItemDisplayContext.GUI, level, entity, seed, root, WALK, depth);
            java.util.Arrays.fill(WALK, 0, depth, null);
            misses++;
            return fresh;
         }
         pathHash = ItemModelInputs.pathHash(WALK, depth);
         GuiWaveStats.inc(GuiWaveStats.ITEM_KEY_DYNAMIC);
      }
      try {
         return lookupClassified(resolver, root, entity, level, stack, seed, depth, pathHash);
      } finally {
         if (depth > 0) {
            java.util.Arrays.fill(WALK, 0, depth, null);
         }
      }
   }

   private static @Nullable TrackingItemStackRenderState lookupClassified(
      ItemModelResolver resolver, ItemRoots.Root root, @Nullable LivingEntity entity, @Nullable Level level,
      ItemStack stack, int seed, int depth, int pathHash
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
               shadow(resolver, entity, level, stack, seed, hit, root.id);
               return hit;
            }
         } else {
            inst = null;
         }
      }
      if (inst == null && headWaiting(stack)) {
         return null;
      }
      // decision inputs are in the path, leaves are stack-only: components a leaf can't read never enter the key
      ItemStack drawn = root.drawn(stack);
      int hash = visualHash(drawn);
      LOOKUP_KEY.set(hash, seed, hasEntity, root.model, drawn, WALK, depth, pathHash);
      TrackingItemStackRenderState shared = SHARED_CACHE.get(LOOKUP_KEY);
      LOOKUP_KEY.set(0, 0, false, null, ItemStack.EMPTY);
      if (shared != null) {
         hits++;
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, shared, WALK, depth);
         shadow(resolver, entity, level, stack, seed, shared, root.id);
         return shared;
      }
      if (depth > 0) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_DYNAMIC_MISS);
      }
      TrackingItemStackRenderState resolved = new TrackingItemStackRenderState();
      HeadProfiles.begin();
      boolean walked;
      java.util.concurrent.CompletableFuture<?> skin;
      try {
         walked = ItemRoots.resolve(resolver, resolved, stack, ItemDisplayContext.GUI, level, entity, seed, root, WALK, depth);
      } finally {
         skin = HeadProfiles.end();
      }
      misses++;
      if (skin != null) {
         return deferHead(stack, skin, resolved);
      }
      // !walked: vanilla reached another root than the walked one and resolved this itself; drawn, never cached
      if (walked && !resolved.isOversizedInGui()) {
         Object[] path = depth > 0 ? java.util.Arrays.copyOf(WALK, depth) : null;
         putShared(new Key(hash, seed, hasEntity, root.model, drawn.copyWithCount(1), path, depth, pathHash), resolved);
         recordInstance(stack, inst, item, comps, version, seed, hasEntity, resolved, WALK, depth);
      }
      return resolved;
   }

   // debug: evaluates the model's properties a second time (compass / clock wobble advances twice per frame while on)
   private static void shadow(
      ItemModelResolver resolver, @Nullable LivingEntity entity, @Nullable Level level, ItemStack stack, int seed,
      TrackingItemStackRenderState cached, @Nullable Identifier modelId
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
      resolver.updateForTopItem(s, stack, ItemDisplayContext.GUI, level, entity, seed);
      if (!io.github.aeterna.ItemModelMemo.sameResolution(cached, s) || !cached.getModelIdentity().equals(s.getModelIdentity())) {
         GuiWaveStats.inc(GuiWaveStats.ITEM_SHADOW_MISMATCH);
         if (shadowLogs++ < 64) {
            Aeterna.LOG.warn("[GUI][ITEM_CACHE_SHADOW] mismatch model={} item={} count={} seed={} entity={}", modelId, stack.getItem(), stack.getCount(), seed,
               entity != null);
         }
      }
      s.clear();
   }

   private static boolean isNonVisualComponent(DataComponentType<?> type) {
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
         || type == DataComponents.VILLAGER_FOOD;
   }

   // HUD hotbar key term; with model inputs on, decisionsReadNonVisual (derived at reload) keeps every component
   public static int visualFingerprint(ItemStack stack) {
      if (GuiWaveStats.itemModelInputs && ItemModelInputs.decisionsReadNonVisual) {
         if (stack.getComponents() instanceof ComponentVersionHolder holder) {
            return 31 * visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), IGNORE_NOTHING) + System.identityHashCode(holder.aeterna$prototypeMap());
         }
         return ItemStack.hashItemAndComponents(stack);
      }
      return visualHash(stack);
   }

   private static int visualHash(ItemStack stack) {
      if (stack.getComponents() instanceof ComponentVersionHolder holder) {
         DataComponentMap proto = holder.aeterna$prototypeMap();
         int h = visualPatchHash(stack.getItem(), holder.aeterna$patchMap(), NON_VISUAL);
         return 31 * h + System.identityHashCode(proto);
      }
      return ItemStack.hashItemAndComponents(stack);
   }

   private static boolean sameVisualItem(ItemStack a, ItemStack b) {
      if (a.getItem() != b.getItem()) {
         return false;
      }
      if (a.getComponents() instanceof ComponentVersionHolder ha && b.getComponents() instanceof ComponentVersionHolder hb) {
         if (ha.aeterna$prototypeMap() != hb.aeterna$prototypeMap()) {
            return ItemStack.isSameItemSameComponents(a, b);
         }
         return sameVisualPatch(ha.aeterna$patchMap(), hb.aeterna$patchMap(), NON_VISUAL);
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

   // A head skin the resolution drew was still loading: draw this default-skin resolution once, keep nothing, and hand the stack
   // to vanilla until the lookup is done (the frame it lands, the next lookup resolves and keeps the real skin).
   private static TrackingItemStackRenderState deferHead(ItemStack stack, java.util.concurrent.CompletableFuture<?> skin, TrackingItemStackRenderState resolved) {
      headDeferred++;
      HEAD_WAIT.put(stack, skin);
      return resolved;
   }

   private static boolean headWaiting(ItemStack stack) {
      java.util.concurrent.CompletableFuture<?> skin = HEAD_WAIT.get(stack);
      if (skin == null) {
         return false;
      }
      if (!skin.isDone()) {
         headWaits++;
         return true;
      }
      HEAD_WAIT.remove(stack);
      return false;
   }

   // removeEldestEntry holds the LRU at the cap one entry per put; a cap lowered in Tuning is trimmed here (rare: an iterator)
   private static void putShared(Key key, TrackingItemStackRenderState state) {
      SHARED_CACHE.put(key, state);
      int size = SHARED_CACHE.size();
      int cap = io.github.aeterna.Tunables.guiItemSharedMax;
      if (size > cap) {
         var it = SHARED_CACHE.values().iterator();
         for (; size > cap && it.hasNext(); size--) {
            it.next();
            it.remove();
            sharedEvictions++;
         }
      }
      if (size > sharedPeak) {
         sharedPeak = size;
      }
   }

   public static int sharedSize() {
      return SHARED_CACHE.size();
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
      // the root vanilla resolves with (ItemRoots): equal visual components may still be drawn from different roots
      @Nullable ItemModel root;
      ItemStack stack;
      Object @Nullable [] path;
      int depth;
      int pathHash;

      Key(int hash, int seed, boolean hasEntity, @Nullable ItemModel root, ItemStack stack) {
         this(hash, seed, hasEntity, root, stack, null, 0, 0);
      }

      Key(int hash, int seed, boolean hasEntity, @Nullable ItemModel root, ItemStack stack, Object @Nullable [] path, int depth, int pathHash) {
         this.set(hash, seed, hasEntity, root, stack, path, depth, pathHash);
      }

      void set(int hash, int seed, boolean hasEntity, @Nullable ItemModel root, ItemStack stack) {
         this.set(hash, seed, hasEntity, root, stack, null, 0, 0);
      }

      void set(int hash, int seed, boolean hasEntity, @Nullable ItemModel root, ItemStack stack, Object @Nullable [] path, int depth, int pathHash) {
         this.hash = hash;
         this.seed = seed;
         this.hasEntity = hasEntity;
         this.root = root;
         this.stack = stack;
         this.path = path;
         this.depth = depth;
         this.pathHash = pathHash;
      }

      @Override
      public int hashCode() {
         int h = 31 * this.hash + this.seed;
         h = 31 * h + (this.hasEntity ? 1 : 0);
         h = 31 * h + System.identityHashCode(this.root);
         return this.depth == 0 ? h : 31 * h + this.pathHash;
      }

      @Override
      public boolean equals(Object obj) {
         return obj instanceof Key o
            && this.hash == o.hash
            && this.seed == o.seed
            && this.hasEntity == o.hasEntity
            && this.root == o.root
            && this.pathHash == o.pathHash
            && samePath(this.path, this.depth, o.path, o.depth)
            && sameVisualItem(this.stack, o.stack);
      }
   }
}
