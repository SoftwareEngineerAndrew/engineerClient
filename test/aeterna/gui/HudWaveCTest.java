package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.gpu.StagedBufferWarmPool;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// HUD wave C invariants: mixin targets exist in the real 26.3 bytecode, derived constants match their vanilla sources,
// event-driven caches only recompute on their events, warm pool keeps its recorded peak, hide routing covers every vanilla
// element except titles/subtitles.
final class HudWaveCTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = HudWaveCTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   private static MethodNode method(ClassNode c, String name, String desc) {
      for (MethodNode m : c.methods) {
         if (m.name.equals(name) && (desc == null || m.desc.equals(desc))) {
            return m;
         }
      }
      throw new AssertionError(c.name + "." + name + desc + " missing in 26.3 bytecode");
   }

   private static int calls(MethodNode m, String owner, String name, String desc) {
      int n = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(desc)) {
            n++;
         }
      }
      return n;
   }

   private static void field(ClassNode c, String name, String desc) {
      assertTrue(c.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc)), c.name + "." + name + " " + desc + " missing");
   }

   @Test
   void everyNewMixinTargetExistsIn26_3Bytecode() throws Exception {
      String gg = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;";
      ClassNode hud = node("net/minecraft/client/gui/Hud");
      method(hud, "extractVignette", "(" + gg + "Lnet/minecraft/world/entity/Entity;)V");
      field(hud, "scopeScale", "F");
      MethodNode cam = method(hud, "extractCameraOverlays", "(" + gg + "Lnet/minecraft/client/DeltaTracker;)V");
      assertEquals(1, calls(cam, "net/minecraft/world/entity/EquipmentSlot", "values", "()[Lnet/minecraft/world/entity/EquipmentSlot;"));
      MethodNode tab = method(hud, "extractTabList", "(" + gg + "Lnet/minecraft/client/DeltaTracker;)V");
      assertEquals(1, calls(tab, "net/minecraft/client/gui/components/PlayerTabOverlay", "extractRenderState",
         "(" + gg + "ILnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V"));

      // HudCrosshairMixin: ordinal 0 = the crosshair sprite with RenderPipelines.CROSSHAIR; the attack indicator follows
      MethodNode cross = method(hud, "extractCrosshair", "(" + gg + "Lnet/minecraft/client/DeltaTracker;)V");
      String blitSprite = "(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V";
      assertTrue(calls(cross, "net/minecraft/client/gui/GuiGraphicsExtractor", "blitSprite", blitSprite) >= 3, "crosshair + indicator sprites");
      boolean crosshairFirst = false;
      for (AbstractInsnNode insn : cross.instructions) {
         if (insn instanceof org.objectweb.asm.tree.FieldInsnNode f && f.owner.equals("net/minecraft/client/renderer/RenderPipelines")) {
            crosshairFirst = f.name.equals("CROSSHAIR");
            break;
         }
      }
      assertTrue(crosshairFirst, "first pipeline read in extractCrosshair is RenderPipelines.CROSSHAIR");

      // HudPacketEpochMixin, FontGenerationMixin
      String pp = "net/minecraft/network/PacketProcessor";
      assertEquals(1, calls(method(node(pp), "processQueuedPackets", null), "java/util/Queue", "poll", "()Ljava/lang/Object;"));
      ClassNode fm = node("net/minecraft/client/gui/font/FontManager");
      method(fm, "apply", null);
      method(fm, "updateOptions", "(Lnet/minecraft/client/Options;)V");

      ClassNode inv = node("net/minecraft/world/entity/player/Inventory");
      method(inv, "setItem", "(ILnet/minecraft/world/item/ItemStack;)V");
      method(inv, "setSelectedSlot", "(I)V");

      ClassNode cds = node("net/minecraft/world/item/ItemCooldowns");
      method(cds, "onCooldownStarted", "(Lnet/minecraft/resources/Identifier;I)V");
      method(cds, "onCooldownEnded", "(Lnet/minecraft/resources/Identifier;)V");
      field(cds, "cooldowns", "Ljava/util/Map;");

      ClassNode cpl = node("net/minecraft/client/multiplayer/ClientPacketListener");
      for (String h : new String[] {
         "handlePlayerInfoUpdate", "handlePlayerInfoRemove", "handleTabListCustomisation", "handleSetPlayerTeamPacket",
         "handleAddObjective", "handleSetDisplayObjective", "handleSetScore", "handleResetScore"
      }) {
         method(cpl, h, null);
      }

      ClassNode atlas = node("net/minecraft/client/gui/render/GuiItemAtlas");
      method(atlas, "drawToSlot", "(IIZLnet/minecraft/client/renderer/item/ItemStackRenderState;)V");
      MethodNode getOrUpdate = method(atlas, "getOrUpdate", null);
      assertEquals(2, calls(getOrUpdate, "net/minecraft/client/gui/render/GuiItemAtlas", "drawToSlot",
         "(IIZLnet/minecraft/client/renderer/item/ItemStackRenderState;)V"), "EMPTY + STALE draw sites");
      for (String f : new String[] {"submitNodeStorage", "featureRenderDispatcher", "textureSize", "slotTextureSize", "texture", "textureView",
         "depthTexture", "depthTextureView", "poseStack", "projection", "projectionMatrixBuffer"}) {
         assertTrue(atlas.fields.stream().anyMatch(x -> x.name.equals(f)), "GuiItemAtlas." + f);
      }

      ClassNode gr = node("net/minecraft/client/gui/render/GuiRenderer");
      field(gr, "itemAtlas", "Lnet/minecraft/client/gui/render/GuiItemAtlas;");
      field(gr, "renderState", "Lnet/minecraft/client/renderer/state/gui/GuiRenderState;");
      assertEquals(1, calls(method(gr, "prepareItemElements", "()V"), "org/apache/commons/lang3/mutable/MutableBoolean", "booleanValue", "()Z"),
         "atlas batch flush hook must be the single booleanValue() after the item loop");
      assertEquals(1, calls(method(gr, "prepareItemAtlas", null), "net/minecraft/client/gui/render/GuiItemAtlas", "computeTextureSizeFor", "(II)I"));

      ClassNode gge = node("net/minecraft/client/gui/GuiGraphicsExtractor");
      method(gge, "setTooltipForNextFrameInternal",
         "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;ZZ)V");

      ClassNode acs = node("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen");
      MethodNode tip = method(acs, "extractTooltip", "(" + gg + "II)V");
      assertEquals(1, calls(tip, "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen", "getTooltipFromContainerItem",
         "(Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;"));
      assertEquals(1, calls(tip, "net/minecraft/world/item/ItemStack", "getTooltipImage", "()Ljava/util/Optional;"));
      assertEquals(1, calls(tip, "net/minecraft/client/gui/GuiGraphicsExtractor", "setTooltipForNextFrame",
         "(Lnet/minecraft/client/gui/Font;Ljava/util/List;Ljava/util/Optional;IILnet/minecraft/resources/Identifier;Z)V"));
   }

   @Test
   void derivedConstantsMatchTheirVanillaSources() throws Exception {
      Class<?> health = Class.forName("net.minecraft.client.gui.components.PlayerTabOverlay$HealthState", false, HudWaveCTest.class.getClassLoader());
      long displayDelay = constant(health, "DISPLAY_UPDATE_DELAY");
      long decreaseBlink = constant(health, "DECREASE_BLINK_DURATION");
      assertEquals(Math.max(displayDelay + 1, decreaseBlink), RetainedHudCache.TAB_HEARTS_ANIM_TICKS);

      Class<?> pool = Class.forName("net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool", false, HudWaveCTest.class.getClassLoader());
      assertEquals(constant(pool, "BUFFER_SIZE_INCREMENT"), StagedBufferWarmPool.SIZE_CLASS_BYTES);

      // 6-row chest + player inventory: largest vanilla container menu
      assertEquals(54 + 36, GuiAtlasBatch.MIN_ATLAS_SLOTS);
   }

   private static long constant(Class<?> c, String name) throws Exception {
      Field f = c.getDeclaredField(name);
      assertTrue(Modifier.isStatic(f.getModifiers()));
      f.setAccessible(true);
      return ((Number)f.get(null)).longValue();
   }

   @Test
   void unitTermAttributionCountsOnlyChangedTermsAndNeverTheFirstBuild() {
      int unit = HudKeys.TERM_UNIT[0];
      long[] now = new long[HudKeys.KT_COUNT];
      long[] at = new long[HudKeys.KT_COUNT];
      long before = HudWaveStats.TERM_CHANGES[0];
      long first = HudWaveStats.UNIT_FIRST_BUILDS[unit];
      now[0] = 7;
      HudWaveStats.attributeUnitTerms(unit, now, at, true);
      assertEquals(before, HudWaveStats.TERM_CHANGES[0], "first build attributes nothing");
      assertEquals(first + 1, HudWaveStats.UNIT_FIRST_BUILDS[unit]);
      HudWaveStats.attributeUnitTerms(unit, now, at, false);
      assertEquals(before, HudWaveStats.TERM_CHANGES[0], "unchanged term");
      now[0] = 8;
      HudWaveStats.attributeUnitTerms(unit, now, at, false);
      assertEquals(before + 1, HudWaveStats.TERM_CHANGES[0]);
      assertEquals(HudKeys.KT_COUNT, HudKeys.KT_NAMES.length);
      assertEquals(HudKeys.KT_COUNT, HudKeys.TERM_UNIT.length);
   }

   private static GpuBuffer fakeBuffer(long size, AtomicBoolean closed) {
      return (GpuBuffer)Proxy.newProxyInstance(GpuBuffer.class.getClassLoader(), new Class<?>[] {GpuBuffer.class}, (p, m, a) -> switch (m.getName()) {
         case "size" -> size;
         case "isClosed" -> closed.get();
         case "close" -> {
            closed.set(true);
            yield null;
         }
         default -> null;
      });
   }

   @Test
   void warmPoolPeakModeKeepsTheRecordedPeakWithoutTtlOrCaps() {
      boolean saved = HudWaveStats.warmPoolPeak;
      HudWaveStats.warmPoolPeak = true;
      try {
         StagedBufferWarmPool.resetSessionPeaks();
         StagedBufferWarmPool pool = new StagedBufferWarmPool();
         long t0 = 1_000_000_000L;
         AtomicBoolean[] closed = new AtomicBoolean[20];
         for (int i = 0; i < closed.length; i++) {
            closed[i] = new AtomicBoolean();
            // 20 x 1 MiB: past the legacy 16-buffer / 16 MiB caps
            pool.offer(fakeBuffer(1L << 20, closed[i]), t0);
         }
         assertEquals(20, pool.count(), "no count/byte cap in peak mode");
         pool.evictExpired(t0 + StagedBufferWarmPool.IDLE_TTL_NS * 100);
         assertEquals(20, pool.count(), "no idle TTL in peak mode");
         for (AtomicBoolean c : closed) {
            assertFalse(c.get());
         }
         assertTrue(StagedBufferWarmPool.peakRetainedBuffers >= 20);
         assertTrue(StagedBufferWarmPool.CLASS_PEAK_WARM[StagedBufferWarmPool.sizeClass(1L << 20)] >= 20);
         assertNotNull(pool.acquireBestFit(1 << 20, 4 << 20));
         assertEquals(19, pool.count());
         long missesBefore = StagedBufferWarmPool.CLASS_MISSES[StagedBufferWarmPool.sizeClass(8L << 20)];
         assertNull(pool.acquireBestFit(8 << 20, 32 << 20));
         assertEquals(missesBefore + 1, StagedBufferWarmPool.CLASS_MISSES[StagedBufferWarmPool.sizeClass(8L << 20)], "misses recorded per size class");
         pool.closeAll();
         assertEquals(0, pool.count());
         assertTrue(StagedBufferWarmPool.peakJson().contains("\"mode\": \"peakDemand\""));
      } finally {
         HudWaveStats.warmPoolPeak = saved;
      }
   }

   @Test
   void tooltipCacheKeyCoversStackComponentsFlagsScreenAndEpoch() {
      Object stack = new Object();
      Object screen = new Object();
      List<Component> lines = List.of();
      int e = TooltipCache.epochForTest();
      TooltipCache.storeKeyForTest(stack, 7, 4, screen, e, false, lines);
      assertTrue(TooltipCache.hit(stack, 7, 4, screen, e));
      assertFalse(TooltipCache.hit(new Object(), 7, 4, screen, e), "other stack instance");
      assertFalse(TooltipCache.hit(stack, 8, 4, screen, e), "components patched in place");
      assertFalse(TooltipCache.hit(stack, 7, 5, screen, e), "modifier key / advanced tooltips");
      assertFalse(TooltipCache.hit(stack, 7, 4, new Object(), e), "other screen");
      TooltipCache.bumpEpoch();
      assertFalse(TooltipCache.hit(stack, 7, 4, screen, TooltipCache.epochForTest()), "content owner bumped the epoch");
      TooltipCache.storeKeyForTest(stack, -1, 4, screen, e, false, lines);
      assertFalse(TooltipCache.hit(stack, -1, 4, screen, e), "untracked component map is never reused");
      TooltipCache.storeKeyForTest(stack, 7, 4, screen, e, true, lines);
      assertFalse(TooltipCache.hit(stack, 7, 4, screen, e), "animated (chroma) builds are never reused");
      TooltipCache.clear();
   }

   @Test
   void registryScanCountsOnlyNonVanillaElementsAndAttachedOnlySkipsVanilla() {
      AtomicInteger calls = new AtomicInteger();
      net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.fromNamespaceAndPath("hudwavetest", "probe");
      net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementAfter(
         net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.SUBTITLES, id, (g, dt) -> calls.incrementAndGet());
      HudRegistryScan.refresh();
      assertFalse(HudRegistryScan.unavailable());
      assertEquals(1, HudRegistryScan.attached(HudRegistryScan.SUBTITLES));
      assertEquals(0, HudRegistryScan.attached(HudRegistryScan.CHAT));
      HudRegistryScan.extractAttachedOnly(HudRegistryScan.SUBTITLES, null, null);
      assertEquals(1, calls.get(), "attached element drawn, vanilla element (root id) skipped");
      HudRegistryScan.extractAttachedOnly(HudRegistryScan.CHAT, null, null);
      assertEquals(1, calls.get());
      assertTrue(HudRegistryScan.toJson().contains("\"subtitles\": 1"));
   }

   @Test
   void thirdPartyCaptureSkipFollowsToggleSleepAndRegistry() {
      boolean saved = HudWaveStats.skipIdleThirdParty;
      try {
         HudRegistryScan.refresh();
         boolean registryEmptyAtSleep = HudRegistryScan.attached(HudRegistryScan.SLEEP) == 0;
         HudWaveStats.skipIdleThirdParty = true;
         assertEquals(registryEmptyAtSleep, RetainedHudCache.thirdPartyIdle(false));
         assertFalse(RetainedHudCache.thirdPartyIdle(true), "vanilla sleep fade draws in that slot");
         HudWaveStats.skipIdleThirdParty = false;
         assertFalse(RetainedHudCache.thirdPartyIdle(false), "A/B off = capture every tick as before");
      } finally {
         HudWaveStats.skipIdleThirdParty = saved;
      }
   }

   @Test
   void hideRoutingCoversEveryVanillaElementExceptTitlesAndSubtitles() throws Exception {
      String src = Files.readString(Path.of("src/aeterna/mixin/HudRetainedCacheMixin.java"));
      String[] wraps = src.split("@WrapOperation");
      int routed = 0;
      for (int i = 1; i < wraps.length; i++) {
         String w = wraps[i];
         if (w.contains("Hud;extractSlot(") || w.contains("method = \"extractHotbarAndDecorations\"")) {
            // inside extractItemHotbar / Q17 unit boundaries inside extractHotbarAndDecorations: routed with the hotbar group
            continue;
         }
         boolean exempt = w.contains("extractTitle(") || w.contains("extractSubtitleOverlay(");
         if (exempt) {
            assertFalse(w.contains("povHidesVanilla"), "titles/subtitles stay visible over POV views");
         } else {
            assertTrue(w.contains("povHidesVanilla") && w.contains("HudRegistryScan.extractAttachedOnly"), "unrouted wrap: " + w.substring(0, Math.min(200, w.length())));
            routed++;
         }
      }
      assertEquals(11, routed,"camera overlays, crosshair, hotbar group, sleep, scoreboard, effects, boss, demo, actionbar, chat, tab");
      String pov = Files.readString(Path.of("src/pov/PosePov.kt"));
      assertFalse(pov.contains("HudElementRegistry.replaceElement("),"PosePov must not install per-element wrappers (routing lives in HudRetainedCacheMixin)");
   }

   @Test
   void povHideIsPartOfEveryRetainedLayerKey() throws Exception {
      String keys = Files.readString(Path.of("src/aeterna/gui/HudKeys.java"));
      assertTrue(keys.contains("return mix(h, povHide ? 1 : 0);"), "every vanilla unit key (hotbar + static layers)");
      String eng = Files.readString(Path.of("src/hud/EngineerHudCache.kt"));
      assertTrue(eng.contains("base = mix(base, if (povHide) 1 else 0)"), "engineer layers key");
   }

   @Test
   void agentsRuleThreeMatchesTheOverlayCode() throws Exception {
      String agents = Files.readString(Path.of("AGENTS.md"));
      assertTrue(agents.contains("drawn live every frame while active"), "rule 3 must describe overlays as live draws gated by cached activity");
      assertFalse(agents.contains("overlay(name, hash) { draw }`. Drawing only draws"), "old rule 3 wording (overlay hash as cache key) is gone");
   }

   @Test
   void slotPlanFreshnessAndSearchBarHookUsePlan() throws Exception {
      String adm = Files.readString(Path.of("src/adm/mixin/mixins/AbstractContainerScreenMixin.java"));
      assertTrue(adm.contains("SlotPlan.beginSlot"));
      assertTrue(adm.contains("SlotPlan.beginFrame"));
      String tail = Files.readString(Path.of("src/mixin/SearchBarSlotMixin.java"));
      assertTrue(tail.contains("SlotPlan.afterBody"), "TAIL runs planned tail ops + search shading via afterBody (G-B3)");
      assertFalse(tail.contains("ItemProtection.markSlot"));
      String prot = Files.readString(Path.of("src/skyblock/ItemProtection.kt"));
      assertFalse(prot.contains("now - shownAt > 1000"), "wall-clock protected-cache clear replaced by versioning");
   }

   @Test
   void hudVersionsCountEvents() {
      int h = HudVersions.hotbar;
      HudVersions.bumpHotbar();
      assertEquals(h + 1, HudVersions.hotbar);
      int t = HudVersions.tab;
      HudVersions.tabScoreChanged(1234);
      assertEquals(t + 1, HudVersions.tab);
      assertEquals(1234, HudVersions.tabScoreTick);
      int o = HudVersions.overlay;
      HudVersions.markOverlayDirty();
      assertEquals(o + 1, HudVersions.overlay);
   }

   @Test
   void atlasBatchGrowsAndReleasesItems() {
      // G-V1: the batch no longer holds items (drawToSlot runs for real; the batch only counts deferred submits per lighting group)
      GuiAtlasBatch b = new GuiAtlasBatch();
      for (int i = 0; i < 200; i++) {
         b.add((i & 1) == 0 ? GuiAtlasBatch.GROUP_FLAT : GuiAtlasBatch.GROUP_3D);
      }
      assertEquals(200, b.count);
      assertEquals(100, b.groupCount[GuiAtlasBatch.GROUP_3D]);
      b.reset();
      assertEquals(0, b.count);
   }

   @Test
   void hudWaveJsonHasEverySection() {
      String json = HudWaveStats.toJson();
      for (String key : new String[] {"\"config\"", "\"counters\"", "\"unitTerms\"", "\"unitFirstBuilds\"", "\"frameCost\"", "\"hudRegistry\"", "\"warmPool\"", "\"versions\"", "\"tooltipHitPct\""}) {
         assertTrue(json.contains(key), key);
      }
      assertEquals(HudWaveStats.COUNT, HudWaveStats.NAMES.length);
      assertEquals(HudUnits.UNIT_COUNT, HudUnits.NAMES.length);
      assertEquals(HudUnits.UNIT_COUNT, HudUnits.LAYER.length);
   }

   // every HUD Engine switch is in the prof config (inventory: Vignette Tick Cache was not, so dumps could not say which arm ran)
   @Test
   void everyWaveSwitchIsInTheProfConfig() throws Exception {
      String src = Files.readString(Path.of("src/aeterna/gui/HudWaveStats.java"));
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("public static (?:volatile )?boolean (\\w+)\\s*=").matcher(src);
      int n = 0;
      while (m.find()) {
         n++;
         assertTrue(src.contains("appendBool(sb, \"" + m.group(1) + "\""), m.group(1) + " missing from HudWaveStats.toJson config");
      }
      assertTrue(n >= 23, "switches found: " + n);
   }
}
