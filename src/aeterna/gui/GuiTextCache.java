package io.github.aeterna.gui;

import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import org.jspecify.annotations.Nullable;

/**
 * Caches shaped {@link FormattedCharSequence}s for raw strings and {@link Font.PreparedText} glyph layouts
 * for GUI/HUD text so static labels in chests, terminals, scoreboards, and mod HUDs do not re-run
 * shaping and glyph layout every frame.
 */
public final class GuiTextCache {
   private static final int MAX_STRING_ENTRIES = 2048;
   private static final int MAX_PREPARED_ENTRIES = 2048;
   private static final FormattedCharSequence OBFUSCATED_STRING = sink -> true;

   // accessOrder = true (LRU) keeps persistent HUD labels (scoreboard, coords, hotbar) resident
   // when transient chat or tooltip strings churn through the cache.
   private static final LinkedHashMap<String, FormattedCharSequence> STRING_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<String, FormattedCharSequence> eldest) {
         return this.size() > MAX_STRING_ENTRIES;
      }
   };

   private static final LinkedHashMap<FormattedCharSequence, CachedText> PREPARED_CACHE = new LinkedHashMap<>(256, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<FormattedCharSequence, CachedText> eldest) {
         return this.size() > MAX_PREPARED_ENTRIES;
      }
   };
   private static final CachedText NON_CACHEABLE = new CachedText();
   private static final ObfuscationSniffSequence SNIFF_SEQUENCE = new ObfuscationSniffSequence();

   public static long hits;
   public static long misses;

   private GuiTextCache() {
   }

   public static void clear() {
      STRING_CACHE.clear();
      PREPARED_CACHE.clear();
   }

   public static boolean containsObfuscatedCode(String text) {
      int len = text.length();
      for (int i = text.indexOf('\u00a7'); i >= 0 && i + 1 < len; i = text.indexOf('\u00a7', i + 1)) {
         char code = text.charAt(i + 1);
         if (code == 'k' || code == 'K') {
            return true;
         }
      }
      return false;
   }

   public static @Nullable FormattedCharSequence getOrShapeString(String text) {
      if (!Aeterna.enabled || !Aeterna.guiTextCache || text.isEmpty()) {
         return null;
      }
      FormattedCharSequence cached = STRING_CACHE.get(text);
      if (cached != null) {
         return cached == OBFUSCATED_STRING ? null : cached;
      }
      if (containsObfuscatedCode(text)) {
         STRING_CACHE.put(text, OBFUSCATED_STRING);
         return null;
      }
      FormattedCharSequence visual = Language.getInstance().getVisualOrder(FormattedText.of(text));
      // When Polydium's PreparedTextCache is active, return the raw immutable lambda directly so
      // Polydium's identity-based seen() fast-path hits without wrapping overhead.
      cached = ModCompat.HAS_POLYDIUM_TEXT_CACHE ? visual : new SafeCharSequence(visual);
      STRING_CACHE.put(text, cached);
      return cached;
   }

   public static Font.@Nullable PreparedText getOrPrepare(
      Font font,
      FormattedCharSequence text,
      int x,
      int y,
      int color,
      boolean dropShadow,
      boolean includeEmpty,
      int backgroundColor
   ) {
      // Polydium's MixinPreparedTextCache already caches Font.prepareText by content + identity
      // with FontGeneration invalidation and obfuscation rejection. Yielding avoids double-caching
      // and prevents ObfuscationSniffSequence from breaking Polydium's seen() identity fast-path.
      if (!Aeterna.enabled || !Aeterna.guiTextCache || ModCompat.HAS_POLYDIUM_TEXT_CACHE) {
         return null;
      }

      CachedText entry = PREPARED_CACHE.get(text);
      if (entry == NON_CACHEABLE) {
         return null;
      }
      if (entry != null) {
         Font.PreparedText hit = entry.find(font, x, y, color, dropShadow, includeEmpty, backgroundColor);
         if (hit != null) {
            hits++;
            return hit;
         }
         Font.PreparedText prepared = font.prepareText(text, (float)x, (float)y, color, dropShadow, includeEmpty, backgroundColor);
         misses++;
         entry.store(font, x, y, color, dropShadow, includeEmpty, backgroundColor, prepared);
         return prepared;
      }

      if (text instanceof SafeCharSequence) {
         Font.PreparedText prepared = font.prepareText(text, (float)x, (float)y, color, dropShadow, includeEmpty, backgroundColor);
         misses++;
         entry = new CachedText();
         entry.store(font, x, y, color, dropShadow, includeEmpty, backgroundColor, prepared);
         PREPARED_CACHE.put(text, entry);
         return prepared;
      }

      // Single-pass obfuscation check: Font.prepareText invokes accept() synchronously and does not
      // retain the FormattedCharSequence reference, so sniffing during prepareText avoids a pre-walk.
      ObfuscationSniffSequence sniffer = SNIFF_SEQUENCE;
      FormattedCharSequence prevTarget = sniffer.target;
      boolean prevObfuscated = sniffer.obfuscated;
      sniffer.target = text;
      sniffer.obfuscated = false;
      Font.PreparedText prepared;
      boolean obfuscated;
      try {
         prepared = font.prepareText(sniffer, (float)x, (float)y, color, dropShadow, includeEmpty, backgroundColor);
         obfuscated = sniffer.obfuscated;
      } finally {
         sniffer.target = prevTarget;
         sniffer.obfuscated = prevObfuscated;
      }
      misses++;
      if (obfuscated) {
         PREPARED_CACHE.put(text, NON_CACHEABLE);
         return prepared;
      }

      entry = new CachedText();
      entry.store(font, x, y, color, dropShadow, includeEmpty, backgroundColor, prepared);
      PREPARED_CACHE.put(text, entry);
      return prepared;
   }

   public static boolean sniffAndAccept(FormattedCharSequence seq, FormattedCharSink sink) {
      ObfuscationSniffSequence sniffer = SNIFF_SEQUENCE;
      FormattedCharSequence prevTarget = sniffer.target;
      boolean prevObfuscated = sniffer.obfuscated;
      sniffer.target = seq;
      sniffer.obfuscated = false;
      try {
         sniffer.accept(sink);
         return sniffer.obfuscated;
      } finally {
         sniffer.target = prevTarget;
         sniffer.obfuscated = prevObfuscated;
      }
   }

   private static final class SafeCharSequence implements FormattedCharSequence {
      private final FormattedCharSequence delegate;

      SafeCharSequence(FormattedCharSequence delegate) {
         this.delegate = delegate;
      }

      @Override
      public boolean accept(FormattedCharSink sink) {
         return this.delegate.accept(sink);
      }
   }

   private static final class ObfuscationSniffSequence implements FormattedCharSequence, FormattedCharSink {
      @Nullable FormattedCharSequence target;
      @Nullable FormattedCharSink downstream;
      boolean obfuscated;

      @Override
      public boolean accept(FormattedCharSink sink) {
         FormattedCharSequence seq = this.target;
         if (seq == null) {
            return true;
         }
         FormattedCharSink prevDownstream = this.downstream;
         this.downstream = sink;
         try {
            return seq.accept(this);
         } finally {
            this.downstream = prevDownstream;
         }
      }

      @Override
      public boolean accept(int index, Style style, int codePoint) {
         if (style.isObfuscated()) {
            this.obfuscated = true;
         }
         FormattedCharSink sink = this.downstream;
         return sink == null || sink.accept(index, style, codePoint);
      }
   }

   private static final class CachedText {
      private static final int MAX_VARIANTS = 4;
      private final @Nullable Variant[] variants = new Variant[MAX_VARIANTS];
      private @Nullable Variant lastHit;
      private int nextSlot;

      Font.@Nullable PreparedText find(
         Font font, int x, int y, int color, boolean dropShadow, boolean includeEmpty, int backgroundColor
      ) {
         Variant last = this.lastHit;
         if (last != null && last.matches(font, x, y, color, dropShadow, includeEmpty, backgroundColor)) {
            return last.prepared;
         }
         for (int i = 0; i < MAX_VARIANTS; i++) {
            Variant v = this.variants[i];
            if (v == null) {
               return null;
            }
            if (v != last && v.matches(font, x, y, color, dropShadow, includeEmpty, backgroundColor)) {
               this.lastHit = v;
               return v.prepared;
            }
         }
         return null;
      }

      void store(
         Font font,
         int x,
         int y,
         int color,
         boolean dropShadow,
         boolean includeEmpty,
         int backgroundColor,
         Font.PreparedText prepared
      ) {
         Variant v = new Variant(font, x, y, color, dropShadow, includeEmpty, backgroundColor, prepared);
         this.variants[this.nextSlot] = v;
         this.lastHit = v;
         this.nextSlot = (this.nextSlot + 1) % MAX_VARIANTS;
      }
   }

   private record Variant(
      Font font,
      int x,
      int y,
      int color,
      boolean dropShadow,
      boolean includeEmpty,
      int backgroundColor,
      Font.PreparedText prepared
   ) {
      boolean matches(Font font, int x, int y, int color, boolean dropShadow, boolean includeEmpty, int backgroundColor) {
         return this.font == font
            && this.x == x
            && this.y == y
            && this.color == color
            && this.dropShadow == dropShadow
            && this.includeEmpty == includeEmpty
            && this.backgroundColor == backgroundColor;
      }
   }
}
