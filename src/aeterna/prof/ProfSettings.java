package io.github.aeterna.prof;

import com.adm.clickgui.settings.Setting;
import com.adm.clickgui.settings.impl.BooleanSetting;
import com.adm.clickgui.settings.impl.HUDSetting;
import com.adm.clickgui.settings.impl.NumberSetting;
import com.adm.clickgui.settings.impl.SelectorSetting;
import com.adm.clickgui.settings.impl.StringSetting;
import com.adm.features.Module;
import com.adm.features.ModuleManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Settings provenance for a prof session: every module's enabled state, every HUD's on/off and every Boolean/Number/Selector/String setting at the
 * start, and each change during the session (polled once per window, comparing the held value objects, so a poll with no
 * change allocates nothing). Booleans are read through raw, the user's value: A/B overrides are not settings changes.
 * Render thread only.
 */
final class ProfSettings {
   private ProfSettings() {}

   // past this many recorded changes only the count grows (memory guard for a session that drags a slider for minutes)
   static final int MAX_CHANGES = 10_000;

   private static Module[] modules = new Module[0];
   private static Setting<?>[] tracked = new Setting<?>[0];
   private static String[] keys = new String[0];
   private static int[] owner = new int[0];
   private static @Nullable Object[] last = new Object[0];
   private static boolean[] lastEnabled = new boolean[0];
   private static final List<String> CHANGES = new ArrayList<>();
   private static long changesDropped;
   private static String startJson = "{}";

   static boolean tracks(Setting<?> s) {
      return s instanceof BooleanSetting || s instanceof NumberSetting<?> || s instanceof SelectorSetting<?> || s instanceof StringSetting
         || s instanceof HUDSetting;
   }

   static @Nullable Object valueOf(Setting<?> s) {
      if (s instanceof BooleanSetting b) {
         return b.raw;
      }
      // a HUD's value is its element (same object when toggled): its on/off state is what changes rebuild cost
      return s instanceof HUDSetting h ? (Object)h.getHud().getEnabled() : s.getValue();
   }

   static void start() {
      List<Module> ms = new ArrayList<>(ModuleManager.INSTANCE.getModules().values());
      List<Setting<?>> ts = new ArrayList<>();
      List<String> ks = new ArrayList<>();
      List<Integer> os = new ArrayList<>();
      for (int mi = 0; mi < ms.size(); mi++) {
         Module m = ms.get(mi);
         for (Setting<?> s : m.getSettings().values()) {
            if (tracks(s)) {
               ts.add(s);
               ks.add(m.getName() + "/" + s.getName());
               os.add(mi);
            }
         }
      }
      owner = new int[os.size()];
      for (int i = 0; i < owner.length; i++) {
         owner[i] = os.get(i);
      }
      modules = ms.toArray(new Module[0]);
      tracked = ts.toArray(new Setting<?>[0]);
      keys = ks.toArray(new String[0]);
      last = new Object[tracked.length];
      lastEnabled = new boolean[modules.length];
      for (int i = 0; i < tracked.length; i++) {
         last[i] = valueOf(tracked[i]);
      }
      for (int i = 0; i < modules.length; i++) {
         lastEnabled[i] = modules[i].getEnabled();
      }
      CHANGES.clear();
      changesDropped = 0L;
      startJson = snapshotJson();
   }

   /** Records every value that differs from the last poll. */
   static void poll(double tSec) {
      for (int i = 0; i < modules.length; i++) {
         boolean on = modules[i].getEnabled();
         if (on != lastEnabled[i]) {
            record(tSec, modules[i].getName() + "/<enabled>", lastEnabled[i], on);
            lastEnabled[i] = on;
         }
      }
      for (int i = 0; i < tracked.length; i++) {
         Object v = valueOf(tracked[i]);
         if (!Objects.equals(v, last[i])) {
            record(tSec, keys[i], last[i], v);
            last[i] = v;
         }
      }
   }

   private static void record(double tSec, String key, @Nullable Object from, @Nullable Object to) {
      if (CHANGES.size() >= MAX_CHANGES) {
         changesDropped++;
         return;
      }
      CHANGES.add(String.format(Locale.ROOT, "{\"t\": %.1f, \"key\": \"%s\", \"from\": %s, \"to\": %s}", tSec, esc(key), json(from), json(to)));
   }

   static String json(@Nullable Object v) {
      if (v == null) {
         return "null";
      }
      if (v instanceof Boolean || v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
         return v.toString();
      }
      if (v instanceof Number n) {
         double d = n.doubleValue();
         return Double.isFinite(d) ? String.format(Locale.ROOT, "%.6g", d) : "null";
      }
      return "\"" + esc(v instanceof Enum<?> e ? e.name() : v.toString()) + "\"";
   }

   static String esc(String s) {
      StringBuilder sb = new StringBuilder(s.length() + 8);
      for (int i = 0; i < s.length(); i++) {
         char c = s.charAt(i);
         if (c == '"' || c == '\\') {
            sb.append('\\').append(c);
         } else if (c < 0x20) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", (int)c));
         } else {
            sb.append(c);
         }
      }
      return sb.toString();
   }

   // {"Module": {"enabled": b, "settings": {"Name": v, ...}}, ...}
   private static String snapshotJson() {
      StringBuilder sb = new StringBuilder(64 * 1024).append('{');
      int t = 0;
      for (int i = 0; i < modules.length; i++) {
         Module m = modules[i];
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(esc(m.getName())).append("\": {\"enabled\": ").append(lastEnabled[i]).append(", \"settings\": {");
         boolean first = true;
         // tracked was built module by module, so this module's settings are the next run with its owner index
         while (t < tracked.length && owner[t] == i) {
            if (!first) {
               sb.append(", ");
            }
            first = false;
            sb.append('"').append(esc(tracked[t].getName())).append("\": ").append(json(last[t]));
            t++;
         }
         sb.append("}}");
      }
      return sb.append('}').toString();
   }

   static String startJson() {
      return startJson;
   }

   static String changesJson() {
      return "{\"recorded\": " + CHANGES.size() + ", \"dropped\": " + changesDropped + ", \"changes\": [" + String.join(", ", CHANGES) + "]}";
   }
}
