package io.github.aeterna;

/** P25: Minecraft.isTextFilteringEnabled answered from the completed user-properties future (MinecraftTextFilterMemoMixin). */
public final class TextFilterMemo {
   public static volatile boolean enabled = true;
   public static long joins;
   public static long hits;

   private TextFilterMemo() {
   }

   public static final String[] COUNTERS = {"joins", "hits"};

   public static long[] counters() {
      return new long[] {joins, hits};
   }

   public static String line() {
      return "Text filter memo " + (enabled ? "on" : "off") + " hits " + hits + " joins " + joins;
   }
}
