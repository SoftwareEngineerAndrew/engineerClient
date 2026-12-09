package io.github.aeterna;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.GlyphVisitor;
import net.minecraft.client.gui.Font.PreparedText;
import net.minecraft.client.gui.font.EmptyArea;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.font.TextRenderable.Styled;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import org.jspecify.annotations.Nullable;

public final class TextLayoutCache {
   private static int generation;
   private static final IdentityHashMap<Component, TextLayoutCache.Slot> widthSlots = new IdentityHashMap<>(2048);
   private static final IdentityHashMap<FormattedCharSequence, TextLayoutCache.Slot> textSlots = new IdentityHashMap<>(2048);
   private static final TextLayoutCache.ScrambleCheck SCRAMBLE_CHECK = new TextLayoutCache.ScrambleCheck();
   // TTLs and pressure cap: Tunables.text* (Render Engine > Tuning, shown on the HUD Engine HUD).
   private static int frame;
   private static long frameNowNs = System.nanoTime();
   public static long hits;
   public static long misses;
   public static long missFirstLayout;
   public static long missOtherPosition;
   public static long expiredResets;
   private static final boolean DEBUG = Boolean.getBoolean("aeterna.debugText");
   private static final Map<String, Integer> reasons = new TreeMap<>();
   private static final Map<String, Integer> samples = new TreeMap<>();

   private TextLayoutCache() {
   }

   public static void newFrame() {
      frame++;
      frameNowNs = System.nanoTime();
      if (DEBUG && frame % 600 == 0 && !reasons.isEmpty()) {
         Aeterna.LOG.info("Text layouts: {} hits, {} misses; why: {}; new names: {}", hits, misses, reasons, samples);
         reasons.clear();
         samples.clear();
      }

      if ((frame & 31) == 0) {
         sweepMap(widthSlots, frameNowNs);
         sweepMap(textSlots, frameNowNs);
      }
   }

   public static int slotCount() {
      return widthSlots.size() + textSlots.size();
   }

   public static long frameNowNs() {
      return frameNowNs;
   }

   static boolean isSlotExpired(int slotGen, int currentGen, long lastSeenNs, long nowNs, long ttlNs) {
      return slotGen != currentGen || nowNs - lastSeenNs >= ttlNs;
   }

   private static void sweepMap(IdentityHashMap<?, TextLayoutCache.Slot> map, long nowNs) {
      if (map.isEmpty()) {
         return;
      }
      long ttl = map.size() > Tunables.textMaxSlots ? Tunables.textPressureTtlNs : Tunables.textIdleTtlNs;
      map.values().removeIf(slot -> {
         if (isSlotExpired(slot.generation, generation, slot.lastSeenNs, nowNs, ttl)) {
            slot.retireGpu();
            return true;
         }
         return false;
      });
   }

   public static void clear() {
      for (TextLayoutCache.Slot slot : widthSlots.values()) {
         slot.retireGpu();
      }
      for (TextLayoutCache.Slot slot : textSlots.values()) {
         slot.retireGpu();
      }
      widthSlots.clear();
      textSlots.clear();
      generation++;
   }

   public static int cachedWidth(Component text) {
      if (!Aeterna.enabled || !Aeterna.nameTagLayouts) {
         return -1;
      }

      TextLayoutCache.Slot slot = widthSlot(text, false);
      if (slot == null || slot.scrambled) {
         return -1;
      }

      return slot.width;
   }

   public static void storeWidth(Component text, int width) {
      if (Aeterna.enabled && Aeterna.nameTagLayouts) {
         TextLayoutCache.Slot slot = widthSlot(text, true);
         if (slot != null && !slot.scrambled) {
            slot.width = width;
         }
      }
   }

   private static TextLayoutCache.@Nullable Slot widthSlot(Component text, boolean create) {
      LayoutHolder holder = text instanceof LayoutHolder h ? h : null;
      TextLayoutCache.Slot slot = holder != null ? (TextLayoutCache.Slot)holder.aeterna$layoutSlot() : widthSlots.get(text);
      if (slot == null) {
         if (!create) {
            return null;
         }

         slot = new TextLayoutCache.Slot(isScrambledComponent(text));
         if (holder != null) {
            holder.aeterna$setLayoutSlot(slot);
         } else {
            widthSlots.put(text, slot);
         }
      } else if (isSlotExpired(slot.generation, generation, slot.lastSeenNs, frameNowNs, Tunables.textIdleTtlNs)) {
         if (!create) {
            return null;
         }

         slot.reset(isScrambledComponent(text));
      }

      slot.lastSeenNs = frameNowNs;
      return slot;
   }

   static TextLayoutCache.@Nullable Layout layoutFor(Text text, Font font, boolean allowPrepare) {
      return layoutFor(
         text.string(), text.x(), text.y(), text.color(), text.backgroundColor(), text.dropShadow(), text.outlineColor(), font, allowPrepare
      );
   }

   // = layoutFor(new Text(string, x, y, ...)) without the record (direct hologram name tags).
   static TextLayoutCache.@Nullable Layout layoutFor(
      FormattedCharSequence string, float x, float y, int color, int bg, boolean shadow, int outline, Font font, boolean allowPrepare
   ) {
      TextLayoutCache.Slot slot = textSlot(string);
      if (slot == null) {
         return null;
      }

      TextLayoutCache.Layout matched = slot.match(x, y, color, bg, shadow, outline);
      if (matched != null) {
         if (allowPrepare && outline == 0) {
            if (matched.text != null) {
               hits++;
               if (StateVerifier.active) {
                  StateVerifier.checkText(matched.text, font.prepareText(string, x, y, color, shadow, false, bg));
               }
            } else {
               misses++;
               matched.text = font.prepareText(string, x, y, color, shadow, false, bg);
            }
         }

         return matched;
      }

      PreparedText prepared = null;
      if (allowPrepare && outline == 0) {
         misses++;
         // always-on zero-alloc miss reasons; the String-keyed breakdown only with -Daeterna.debugText
         if (slot.first == null) missFirstLayout++; else missOtherPosition++;
         if (DEBUG) {
            debug(slot.first == null ? "first layout" : "other position " + slot.count(), null);
         }
         prepared = font.prepareText(string, x, y, color, shadow, false, bg);
      }

      TextLayoutCache.Layout layout = new TextLayoutCache.Layout(x, y, color, bg, shadow, outline, prepared);
      slot.add(layout);
      return layout;
   }

   private static TextLayoutCache.@Nullable Slot textSlot(FormattedCharSequence seq) {
      TextLayoutCache.Slot slot = textSlots.get(seq);
      if (slot == null) {
         slot = new TextLayoutCache.Slot(SCRAMBLE_CHECK.check(seq));
         textSlots.put(seq, slot);
      } else if (isSlotExpired(slot.generation, generation, slot.lastSeenNs, frameNowNs, Tunables.textIdleTtlNs)) {
         expiredResets++;
         if (DEBUG) {
            debug("expired idle", null);
         }
         slot.reset(SCRAMBLE_CHECK.check(seq));
      }

      slot.lastSeenNs = frameNowNs;
      return slot.scrambled ? null : slot;
   }

   private static void debug(String reason, @Nullable Component text) {
      if (DEBUG) {
         reasons.merge(reason, 1, Integer::sum);
         if (text != null && samples.size() < 40) {
            samples.merge(text.getString(), 1, Integer::sum);
         }
      }
   }

   private static boolean isScrambledComponent(Component text) {
      return text.visit((style, part) -> style.isObfuscated() ? Optional.of(Boolean.TRUE) : Optional.empty(), Style.EMPTY).isPresent();
   }

   static List<Object> contents(PreparedText text) {
      final List<Object> out = new ArrayList<>();
      text.visit(new GlyphVisitor() {
         @Override
         public void acceptGlyph(Styled glyph) {
            out.add(glyph);
         }

         @Override
         public void acceptEffect(TextRenderable effect) {
            out.add(effect);
         }

         @Override
         public void acceptEmptyArea(EmptyArea area) {
            out.add(area);
         }
      });
      return out;
   }

   static final class Layout {
      final float x;
      final float y;
      final int color;
      final int backgroundColor;
      final boolean dropShadow;
      final int outlineColor;
      @Nullable PreparedText text;
      final NameTagReplay.Entry replay = new NameTagReplay.Entry();

      Layout(float x, float y, int color, int backgroundColor, boolean dropShadow, int outlineColor, @Nullable PreparedText text) {
         this.x = x;
         this.y = y;
         this.color = color;
         this.backgroundColor = backgroundColor;
         this.dropShadow = dropShadow;
         this.outlineColor = outlineColor;
         this.text = text;
      }

      boolean matches(float x, float y, int color, int backgroundColor, boolean dropShadow, int outlineColor) {
         return this.x == x
            && this.y == y
            && this.color == color
            && this.backgroundColor == backgroundColor
            && this.dropShadow == dropShadow
            && this.outlineColor == outlineColor;
      }
   }

   private static final class ScrambleCheck implements FormattedCharSink {
      private boolean scrambled;

      boolean check(FormattedCharSequence seq) {
         this.scrambled = false;
         seq.accept(this);
         return this.scrambled;
      }

      @Override
      public boolean accept(int position, Style style, int codepoint) {
         if (style.isObfuscated()) {
            this.scrambled = true;
            return false;
         }

         return true;
      }
   }

   private static final class Slot {
      int generation;
      long lastSeenNs;
      int width;
      TextLayoutCache.@Nullable Layout first;
      @Nullable List<TextLayoutCache.Layout> extra;
      boolean scrambled;

      Slot(boolean scrambled) {
         this.generation = TextLayoutCache.generation;
         this.lastSeenNs = TextLayoutCache.frameNowNs;
         this.width = -1;
         this.scrambled = scrambled;
      }

      TextLayoutCache.@Nullable Layout match(float x, float y, int color, int backgroundColor, boolean dropShadow, int outlineColor) {
         TextLayoutCache.Layout f = this.first;
         if (f != null && f.matches(x, y, color, backgroundColor, dropShadow, outlineColor)) {
            return f;
         }
         List<TextLayoutCache.Layout> list = this.extra;
         if (list != null) {
            for (int i = 0, n = list.size(); i < n; i++) {
               TextLayoutCache.Layout l = list.get(i);
               if (l.matches(x, y, color, backgroundColor, dropShadow, outlineColor)) {
                  return l;
               }
            }
         }
         return null;
      }

      void add(TextLayoutCache.Layout layout) {
         if (this.first == null) {
            this.first = layout;
         } else {
            if (this.extra == null) {
               this.extra = new ArrayList<>(2);
            }
            this.extra.add(layout);
         }
      }

      int count() {
         return (this.first == null ? 0 : 1) + (this.extra == null ? 0 : this.extra.size());
      }

      void retireGpu() {
         if (this.first != null) {
            this.first.replay.retireGpu();
         }
         if (this.extra != null) {
            for (int i = 0, n = this.extra.size(); i < n; i++) {
               this.extra.get(i).replay.retireGpu();
            }
         }
      }

      void reset(boolean scrambled) {
         this.retireGpu();
         this.generation = TextLayoutCache.generation;
         this.lastSeenNs = TextLayoutCache.frameNowNs;
         this.width = -1;
         this.first = null;
         if (this.extra != null) {
            this.extra.clear();
         }
         this.scrambled = scrambled;
      }
   }
}
