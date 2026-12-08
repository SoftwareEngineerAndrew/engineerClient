package io.github.aeterna;

import java.util.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.*;
import net.minecraft.client.gui.font.*;
import net.minecraft.client.gui.font.TextRenderable.Styled;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.network.chat.*;
import net.minecraft.util.*;
import org.jspecify.annotations.Nullable;

public final class TextLayoutCache {
   static final long SLOT_IDLE_TTL_NS = 5_000_000_000L;
   private static final long PRESSURE_IDLE_TTL_NS = 500_000_000L;
   private static final int MAX_SLOT_COUNT = 8192;
   private static int generation, frame;
   private static long frameNowNs = System.nanoTime();
   private static final IdentityHashMap<Component, Slot> widthSlots = new IdentityHashMap<>(2048);
   private static final IdentityHashMap<FormattedCharSequence, Slot> textSlots = new IdentityHashMap<>(2048);
   private static final ScrambleCheck SCRAMBLE_CHECK = new ScrambleCheck();
   public static long hits, misses;
   private static final boolean DEBUG = Boolean.getBoolean("aeterna.debugText");
   private static final Map<String, Integer> reasons = new TreeMap<>();

   private TextLayoutCache() {}

   public static void newFrame() {
      frame++;
      frameNowNs = System.nanoTime();
      if (DEBUG && frame % 600 == 0 && !reasons.isEmpty()) { Aeterna.LOG.info("Text layouts: {} hits, {} misses; why: {}", hits, misses, reasons); reasons.clear(); }
      if ((frame & 31) == 0) { sweepMap(widthSlots, frameNowNs); sweepMap(textSlots, frameNowNs); }
   }

   public static long frameNowNs() { return frameNowNs; }
   static boolean isSlotExpired(int slotGen, int currentGen, long lastSeenNs, long nowNs, long ttlNs) { return slotGen != currentGen || nowNs - lastSeenNs >= ttlNs; }

   private static void sweepMap(IdentityHashMap<?, Slot> map, long nowNs) {
      if (map.isEmpty()) return;
      long ttl = map.size() > MAX_SLOT_COUNT ? PRESSURE_IDLE_TTL_NS : SLOT_IDLE_TTL_NS;
      map.values().removeIf(s -> { if (isSlotExpired(s.generation, generation, s.lastSeenNs, nowNs, ttl)) { s.retireGpu(); return true; } return false; });
   }

   public static void clear() {
      for (Slot s : widthSlots.values()) s.retireGpu();
      for (Slot s : textSlots.values()) s.retireGpu();
      widthSlots.clear(); textSlots.clear(); generation++;
   }

   public static int cachedWidth(Component text) {
      if (!Aeterna.enabled || !Aeterna.nameTagLayouts) return -1;
      Slot slot = widthSlot(text, false);
      return slot == null || slot.scrambled ? -1 : slot.width;
   }

   public static void storeWidth(Component text, int width) {
      if (!Aeterna.enabled || !Aeterna.nameTagLayouts) return;
      Slot slot = widthSlot(text, true);
      if (slot != null && !slot.scrambled) slot.width = width;
   }

   private static @Nullable Slot widthSlot(Component text, boolean create) {
      LayoutHolder holder = text instanceof LayoutHolder h ? h : null;
      Slot slot = holder != null ? (Slot)holder.aeterna$layoutSlot() : widthSlots.get(text);
      if (slot == null) {
         if (!create) return null;
         slot = new Slot(isScrambledComponent(text));
         if (holder != null) holder.aeterna$setLayoutSlot(slot); else widthSlots.put(text, slot);
      } else if (isSlotExpired(slot.generation, generation, slot.lastSeenNs, frameNowNs, SLOT_IDLE_TTL_NS)) {
         if (!create) return null;
         slot.reset(isScrambledComponent(text));
      }
      slot.lastSeenNs = frameNowNs;
      return slot;
   }

   static @Nullable Layout layoutFor(Text text, Font font, boolean allowPrepare) {
      Slot slot = textSlot(text.string());
      if (slot == null) return null;
      float x = text.x(), y = text.y();
      int color = text.color(), bg = text.backgroundColor(), outline = text.outlineColor();
      boolean shadow = text.dropShadow(), canPrepare = allowPrepare && outline == 0;

      Layout matched = slot.match(x, y, color, bg, shadow, outline);
      if (matched != null) {
         if (canPrepare) {
            if (matched.text != null) {
               hits++;
               if (StateVerifier.active) StateVerifier.checkText(matched.text, font.prepareText(text.string(), x, y, color, shadow, false, bg));
            } else { misses++; matched.text = font.prepareText(text.string(), x, y, color, shadow, false, bg); }
         }
         return matched;
      }
      PreparedText prepared = null;
      if (canPrepare) {
         misses++;
         if (DEBUG) reasons.merge(slot.first == null ? "first layout" : "other position " + slot.count(), 1, Integer::sum);
         prepared = font.prepareText(text.string(), x, y, color, shadow, false, bg);
      }
      Layout layout = new Layout(x, y, color, bg, shadow, outline, prepared);
      slot.add(layout);
      return layout;
   }

   private static @Nullable Slot textSlot(FormattedCharSequence seq) {
      Slot slot = textSlots.get(seq);
      if (slot == null) { slot = new Slot(SCRAMBLE_CHECK.check(seq)); textSlots.put(seq, slot); }
      else if (isSlotExpired(slot.generation, generation, slot.lastSeenNs, frameNowNs, SLOT_IDLE_TTL_NS)) {
         if (DEBUG) reasons.merge("expired idle", 1, Integer::sum);
         slot.reset(SCRAMBLE_CHECK.check(seq));
      }
      slot.lastSeenNs = frameNowNs;
      return slot.scrambled ? null : slot;
   }

   private static boolean isScrambledComponent(Component text) {
      return text.visit((style, part) -> style.isObfuscated() ? Optional.of(Boolean.TRUE) : Optional.empty(), Style.EMPTY).isPresent();
   }

   static List<Object> contents(PreparedText text) {
      List<Object> out = new ArrayList<>();
      text.visit(new GlyphVisitor() {
         @Override public void acceptGlyph(Styled g) { out.add(g); }
         @Override public void acceptEffect(TextRenderable e) { out.add(e); }
         @Override public void acceptEmptyArea(EmptyArea a) { out.add(a); }
      });
      return out;
   }

   static final class Layout {
      final float x, y; final int color, backgroundColor, outlineColor; final boolean dropShadow;
      @Nullable PreparedText text; final NameTagReplay.Entry replay = new NameTagReplay.Entry();
      Layout(float x, float y, int color, int bg, boolean shadow, int outline, @Nullable PreparedText text) {
         this.x = x; this.y = y; this.color = color; this.backgroundColor = bg; this.dropShadow = shadow; this.outlineColor = outline; this.text = text;
      }
      boolean matches(float x, float y, int color, int bg, boolean shadow, int outline) {
         return this.x == x && this.y == y && this.color == color && this.backgroundColor == bg && this.dropShadow == shadow && this.outlineColor == outline;
      }
   }

   private static final class ScrambleCheck implements FormattedCharSink {
      private boolean scrambled;
      boolean check(FormattedCharSequence seq) { scrambled = false; seq.accept(this); return scrambled; }
      @Override public boolean accept(int pos, Style style, int cp) { if (style.isObfuscated()) { scrambled = true; return false; } return true; }
   }

   private static final class Slot {
      int generation = TextLayoutCache.generation, width = -1; long lastSeenNs = TextLayoutCache.frameNowNs;
      @Nullable Layout first; @Nullable List<Layout> extra; boolean scrambled;
      Slot(boolean scrambled) { this.scrambled = scrambled; }
      @Nullable Layout match(float x, float y, int color, int bg, boolean shadow, int outline) {
         if (first != null && first.matches(x, y, color, bg, shadow, outline)) return first;
         if (extra != null) for (int i = 0, n = extra.size(); i < n; i++) if (extra.get(i).matches(x, y, color, bg, shadow, outline)) return extra.get(i);
         return null;
      }
      void add(Layout l) { if (first == null) first = l; else { if (extra == null) extra = new ArrayList<>(2); extra.add(l); } }
      int count() { return (first == null ? 0 : 1) + (extra == null ? 0 : extra.size()); }
      void retireGpu() { if (first != null) first.replay.retireGpu(); if (extra != null) for (int i = 0, n = extra.size(); i < n; i++) extra.get(i).replay.retireGpu(); }
      void reset(boolean scrambled) { retireGpu(); generation = TextLayoutCache.generation; lastSeenNs = TextLayoutCache.frameNowNs; width = -1; first = null; if (extra != null) extra.clear(); this.scrambled = scrambled; }
   }
}
