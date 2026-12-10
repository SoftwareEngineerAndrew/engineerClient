package io.github.aeterna;

import java.util.Map;

// Hypixel's movement packet cadence per entity type, from tools/mob-interp/measure_packet_intervals.py over 5 lossless dungeon
// captures (F7 4a4c04, e7c75a, bad8c2, 8c186d; F6 1fc431). hist[g - 1] = times two consecutive packets of one entity were g
// server ticks apart. POS: move / teleport / position sync, HEAD: rotate_head. Only types with an interpolation handler.
public final class MobPacketIntervals {
   public static final String SOURCE = "5 dungeon captures, 2026-10";

   public static final Map<String, int[]> POS = Map.ofEntries(
      Map.entry("minecraft:armor_stand", new int[]{19524, 2533, 102385, 69, 21, 2439, 1, 0, 803, 3}),
      Map.entry("minecraft:bat", new int[]{0, 0, 8156, 0, 0, 140, 0, 0, 0, 0}),
      Map.entry("minecraft:enderman", new int[]{381, 2096, 9, 29, 0, 12, 1, 3, 3, 5}),
      Map.entry("minecraft:giant", new int[]{29056, 1005, 12948, 6, 0, 12, 1, 1, 8, 2}),
      Map.entry("minecraft:mannequin", new int[]{0, 2739, 0, 1609, 0, 95, 0, 451, 0, 67}),
      Map.entry("minecraft:player", new int[]{3714, 17643, 423, 945, 105, 294, 44, 176, 49, 147}),
      Map.entry("minecraft:silverfish", new int[]{28, 31, 290, 2, 0, 0, 0, 0, 0, 0}),
      Map.entry("minecraft:skeleton", new int[]{826, 14418, 25, 596, 4, 104, 2, 62, 2, 75}),
      Map.entry("minecraft:spider", new int[]{2152, 31551, 254, 6388, 61, 2007, 25, 1037, 11, 581}),
      Map.entry("minecraft:wither", new int[]{9334, 1677, 3987, 61, 3, 7, 2, 2, 0, 19}),
      Map.entry("minecraft:wither_skeleton", new int[]{2813, 10983, 171, 919, 52, 303, 34, 165, 31, 131}),
      Map.entry("minecraft:zombie", new int[]{503, 6000, 1246, 330, 28, 195, 9, 70, 19, 52})
   );

   public static final Map<String, int[]> HEAD = Map.ofEntries(
      Map.entry("minecraft:enderman", new int[]{252, 610, 26, 69, 13, 23, 15, 16, 3, 14}),
      Map.entry("minecraft:mannequin", new int[]{0, 146, 0, 21, 0, 137, 0, 63, 0, 5}),
      Map.entry("minecraft:player", new int[]{1449, 8870, 326, 1123, 212, 521, 106, 378, 95, 242}),
      Map.entry("minecraft:skeleton", new int[]{328, 6863, 38, 637, 40, 318, 19, 226, 19, 166}),
      Map.entry("minecraft:spider", new int[]{725, 17671, 348, 6192, 196, 2400, 132, 1246, 64, 743}),
      Map.entry("minecraft:wither", new int[]{10, 116, 2219, 26, 2, 10, 2, 6, 2, 23}),
      Map.entry("minecraft:wither_skeleton", new int[]{1564, 8466, 234, 1252, 88, 545, 50, 332, 50, 202}),
      Map.entry("minecraft:zombie", new int[]{438, 5492, 594, 255, 42, 179, 21, 115, 43, 79})
   );

   // Agent T 522-recording default tick cadences (DATA_TIMERS.md §7.6, used until a live entity logs 2 server-tick gaps):
   // Spider/zombie/armor_stand/giant/wither POS settle at 3t (150 ms) over all 522 captures; skeleton/wither_skeleton/player/enderman/mannequin at 2t.
   public static final Map<String, Integer> AGENT_T_POS_PRIOR = Map.ofEntries(
      Map.entry("minecraft:armor_stand", 3),
      Map.entry("minecraft:bat", 3),
      Map.entry("minecraft:enderman", 2),
      Map.entry("minecraft:giant", 3),
      Map.entry("minecraft:mannequin", 2),
      Map.entry("minecraft:player", 2),
      Map.entry("minecraft:silverfish", 3),
      Map.entry("minecraft:skeleton", 2),
      Map.entry("minecraft:spider", 3),
      Map.entry("minecraft:wither", 3),
      Map.entry("minecraft:wither_skeleton", 2),
      Map.entry("minecraft:zombie", 3)
   );

   public static final Map<String, Integer> AGENT_T_HEAD_PRIOR = Map.ofEntries(
      Map.entry("minecraft:enderman", 2),
      Map.entry("minecraft:mannequin", 2),
      Map.entry("minecraft:player", 2),
      Map.entry("minecraft:skeleton", 2),
      Map.entry("minecraft:spider", 3),
      Map.entry("minecraft:wither", 3),
      Map.entry("minecraft:wither_skeleton", 2),
      Map.entry("minecraft:zombie", 3)
   );

   private MobPacketIntervals() {
   }
}
