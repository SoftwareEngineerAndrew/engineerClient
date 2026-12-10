package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ZombieRenderState;
import net.minecraft.core.Rotations;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Replay gate cost per representative state (headless: the compare alone; vanilla extract / submit need a level and renderers).
// The steady-state compare of an unchanged state must allocate nothing.
class ReplayGateCostTest {
   private static final int WARMUP = 50_000;
   private static final int RUNS = 200_000;

   @BeforeAll
   static void boot() {
      net.minecraft.SharedConstants.tryDetectVersion();
      net.minecraft.server.Bootstrap.bootStrap();
      try {
         new ItemStack(Items.STONE);
      } catch (NullPointerException unbound) {
         net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
            .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup())
            .forEach(i -> i.apply());
      }
   }

   record Case(String name, Supplier<EntityRenderState> state) {
   }

   static List<Case> cases() {
      List<Case> out = new ArrayList<>();
      out.add(new Case("Zombie armed+armor", () -> {
         ZombieRenderState s = new ZombieRenderState();
         s.headEquipment = new ItemStack(Items.DIAMOND_HELMET);
         s.chestEquipment = new ItemStack(Items.DIAMOND_CHESTPLATE);
         s.rightHandItemStack = new ItemStack(Items.DIAMOND_SWORD);
         s.rightHandItemState.newLayer();
         return s;
      }));
      out.add(new Case("Avatar", AvatarRenderState::new));
      out.add(new Case("ArmorStand head item", () -> {
         ArmorStandRenderState s = new ArmorStandRenderState();
         s.headItem.newLayer();
         s.headPose = new Rotations(10f, 20f, 0f);
         return s;
      }));
      out.add(new Case("ArmorStand armor+hand", () -> {
         ArmorStandRenderState s = new ArmorStandRenderState();
         s.headEquipment = new ItemStack(Items.LEATHER_HELMET);
         s.chestEquipment = new ItemStack(Items.LEATHER_CHESTPLATE);
         s.legsEquipment = new ItemStack(Items.LEATHER_LEGGINGS);
         s.feetEquipment = new ItemStack(Items.LEATHER_BOOTS);
         s.rightHandItemStack = new ItemStack(Items.DIAMOND_PICKAXE);
         s.rightHandItemState.newLayer();
         return s;
      }));
      out.add(new Case("ArmorStand name only", () -> {
         ArmorStandRenderState s = new ArmorStandRenderState();
         s.nameTag = net.minecraft.network.chat.Component.literal("Hologram");
         return s;
      }));
      return out;
   }

   private static long allocated() {
      return ((com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
   }

   @Test
   void unchangedStateComparesEqualWithoutAllocating() {
      StringBuilder table = new StringBuilder("[ReplayGateCost] state | ns/compare | bytes/compare | slots\n");
      List<String> failures = new ArrayList<>();
      for (Case c : cases()) {
         EntityRenderState s = c.state().get();
         int slots = StateKey.slots(s.getClass());
         assertTrue(slots > 0, c.name() + ": keyed");
         long[] key = new long[slots];
         StateKey.compareAndStore(s, key, false, 0L, StateKey.EX_AGE, 0L, 0L, 0L);
         for (int i = 0; i < WARMUP; i++) {
            StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L);
         }
         assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L), c.name() + ": unchanged = equal");
         long b0 = allocated();
         long t0 = System.nanoTime();
         int sink = 0;
         for (int i = 0; i < RUNS; i++) {
            sink += StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L);
         }
         long ns = System.nanoTime() - t0;
         long bytes = allocated() - b0;
         assertEquals(-RUNS, sink);
         table.append(String.format(java.util.Locale.ROOT, "%s | %.1f | %.2f | %d%n", c.name(), (double)ns / RUNS, (double)bytes / RUNS, slots));
         if (bytes >= RUNS / 100) {
            failures.add(c.name() + ": " + bytes + " bytes over " + RUNS + " compares");
         }
      }
      System.out.println(table);
      assertEquals(List.of(), failures);
   }

   // every field of every keyed class (and the nested classes the walk enters) is read by plain getfields or constant getter handles
   @Test
   void readersAndTheCompareNeverReflect() throws Exception {
      for (Case c : cases()) {
         EntityRenderState s = c.state().get();
         long[] key = new long[StateKey.slots(s.getClass())];
         StateKey.compareAndStore(s, key, false, 0L);
      }
      List<Class<?>> classes = new ArrayList<>(StateKey.WALKED);
      for (Case c : cases()) {
         classes.add(c.state().get().getClass());
      }
      for (Class<?> k : classes) {
         StateKey.Plan p = StateKey.planOf(k);
         if (p == null) {
            continue;
         }
         byte[] bytes = ReaderGen.bytes(k, p.fields, p.kinds, p.bound, new ArrayList<>());
         ClassNode node = new ClassNode();
         new ClassReader(bytes).accept(node, 0);
         for (MethodNode m : node.methods) {
            for (AbstractInsnNode i : m.instructions) {
               if (i instanceof MethodInsnNode call) {
                  assertTrue(!call.owner.startsWith("java/lang/reflect/") && !call.name.equals("readSlow"), k.getSimpleName() + " reader calls " + call.owner + "." + call.name);
               }
            }
         }
      }
      ClassNode key = new ClassNode();
      try (java.io.InputStream in = StateKey.class.getResourceAsStream("StateKey.class")) {
         new ClassReader(in.readAllBytes()).accept(key, 0);
      }
      for (MethodNode m : key.methods) {
         if (!List.of("compareAndStore", "ref", "refEnum", "refStack", "refFlat", "owned", "element", "borrowed", "prefix", "hashArray", "stackKey").contains(m.name)) {
            continue;
         }
         for (AbstractInsnNode i : m.instructions) {
            if (i instanceof MethodInsnNode call) {
               assertTrue(!call.owner.startsWith("java/lang/reflect/") && !call.name.equals("readSlow"), "StateKey." + m.name + " calls " + call.owner + "." + call.name);
            }
         }
      }
   }

   private static ClassNode node(String internal) throws java.io.IOException {
      ClassNode n = new ClassNode();
      try (java.io.InputStream in = ReplayGateCostTest.class.getClassLoader().getResourceAsStream(internal + ".class")) {
         new ClassReader(in.readAllBytes()).accept(n, 0);
      }
      return n;
   }

   private static long count(ClassNode c, String method, java.util.function.Predicate<AbstractInsnNode> p) {
      long n = 0;
      for (MethodNode m : c.methods) {
         if (m.name.equals(method)) {
            for (AbstractInsnNode i : m.instructions) {
               if (p.test(i)) {
                  n++;
               }
            }
         }
      }
      return n;
   }

   // the facts the key and the hot-path hooks rest on, against the 26.3 jar
   @Test
   void keyAndHookAssumptionsHold() throws Exception {
      // held stacks are re-copied every extract (a fresh identity each frame), and a copy shares the patch map copy-on-write
      assertEquals(2, count(node("net/minecraft/client/renderer/entity/state/ArmedEntityRenderState"), "extractArmedEntityRenderState",
         i -> i instanceof MethodInsnNode m && m.name.equals("copy") && m.owner.equals("net/minecraft/world/item/ItemStack")));
      ClassNode map = node("net/minecraft/core/component/PatchedDataComponentMap");
      for (MethodNode m : map.methods) {
         if (m.name.equals("copy") && m.desc.equals("()Lnet/minecraft/core/component/PatchedDataComponentMap;")) {
            assertTrue(java.util.stream.StreamSupport.stream(m.instructions.spliterator(), false)
               .anyMatch(i -> i instanceof org.objectweb.asm.tree.FieldInsnNode f && f.name.equals("patch") && f.getOpcode() == org.objectweb.asm.Opcodes.GETFIELD));
         }
      }
      assertTrue(count(map, "ensureMapOwnership", i -> i instanceof org.objectweb.asm.tree.FieldInsnNode f && f.name.equals("copyOnWrite")) >= 2);
      // only the live layer prefix is drawn
      assertTrue(count(node("net/minecraft/client/renderer/item/ItemStackRenderState"), "submit",
         i -> i instanceof org.objectweb.asm.tree.FieldInsnNode f && f.name.equals("activeLayerCount")) >= 1);
      // one call each for the per-entity hooks (a @Redirect needs exactly its one target)
      ClassNode er = node("net/minecraft/client/renderer/entity/EntityRenderer");
      assertEquals(1, count(er, "extractRenderState", i -> i instanceof MethodInsnNode m && m.name.equals("getPackedLightCoords")));
      assertEquals(1, count(er, "extractRenderState", i -> i instanceof MethodInsnNode m && m.name.equals("extractNameTags")
         && m.desc.equals("(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V")));
      assertEquals(1, count(node("net/minecraft/client/renderer/feature/RenderTypeFeatureRenderer$Group"), "getVertexBuilder",
         i -> i instanceof MethodInsnNode m && m.name.equals("getOrAddDraw")));
      // the per-entity hooks never wrap with an Operation (it boxes the arguments into a fresh array on every call)
      ClassNode mixin = node("io/github/aeterna/mixin/EntityAppearanceCacheMixin");
      for (MethodNode m : mixin.methods) {
         List<org.objectweb.asm.tree.AnnotationNode> all = new ArrayList<>();
         if (m.visibleAnnotations != null) {
            all.addAll(m.visibleAnnotations);
         }
         if (m.invisibleAnnotations != null) {
            all.addAll(m.invisibleAnnotations);
         }
         for (org.objectweb.asm.tree.AnnotationNode an : all) {
            assertTrue(!an.desc.contains("WrapOperation"), m.name);
         }
      }
      assertTrue(java.util.Arrays.stream(new String[]{"aeterna$changeCachedNameTags", "aeterna$changeCachedLight"})
         .allMatch(n -> mixin.methods.stream().anyMatch(m -> m.name.equals(n))));
   }

   @Test
   void freshCopyOfAnUnchangedStackComparesEqual() {
      // vanilla re-copies the held stacks every extract (ArmedEntityRenderState.extractArmedEntityRenderState)
      ArmorStandRenderState s = new ArmorStandRenderState();
      ItemStack held = new ItemStack(Items.DIAMOND_PICKAXE);
      s.rightHandItemStack = held.copy();
      long[] key = new long[StateKey.slots(s.getClass())];
      StateKey.compareAndStore(s, key, false, 0L, StateKey.EX_AGE, 0L, 0L, 0L);
      s.rightHandItemStack = held.copy();
      assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L), "copy of the same stack");
      held.setCount(2);
      s.rightHandItemStack = held.copy();
      assertTrue(StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L) >= 0, "count changed");
      held.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("x"));
      s.rightHandItemStack = held.copy();
      assertTrue(StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L) >= 0, "component changed");
      s.rightHandItemStack = held.copy();
      assertEquals(-1, StateKey.compareAndStore(s, key, true, 0L, StateKey.EX_AGE, 0L, 0L, 0L), "copy after the change");
   }
}
