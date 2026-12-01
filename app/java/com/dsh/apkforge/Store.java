package com.dsh.apkforge;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

public class Store {
    private static final String TAG = "APKForge";
    private static final Object LOCK = new Object();
    private static final SecureRandom RNG = new SecureRandom();

    private static File stateFile(Context c) { return new File(c.getFilesDir(), "data/state.json"); }

    public static String newId(String prefix) {
        return prefix + "_" + Long.toString(System.currentTimeMillis(), 36) + "_" + Integer.toString(RNG.nextInt(1296), 36);
    }

    public static JSONObject load(Context c) {
        synchronized (LOCK) {
            File f = stateFile(c);
            JSONObject o = null;
            if (f.isFile()) {
                try (FileInputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[(int) f.length()];
                    int n = in.read(buf);
                    o = new JSONObject(new String(buf, 0, Math.max(0, n), StandardCharsets.UTF_8));
                } catch (Exception e) {
                    Log.w(TAG, "state load failed", e);
                    try {
                        File bad = new File(f.getParentFile(), "state.bad.json");
                        f.renameTo(bad);
                    } catch (Exception ignored) {}
                }
            }
            boolean dirty = o == null;
            if (o == null) o = new JSONObject();
            try {
                if (!o.has("projects")) { o.put("projects", new JSONArray()); dirty = true; }
                if (!o.has("builds")) { o.put("builds", new JSONArray()); dirty = true; }
                JSONObject s = o.optJSONObject("settings");
                if (s == null) { s = new JSONObject(); o.put("settings", s); dirty = true; }
                if (s.optString("token", "").length() < 16) {
                    byte[] b = new byte[18];
                    RNG.nextBytes(b);
                    StringBuilder sb = new StringBuilder();
                    for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
                    s.put("token", sb.toString()); dirty = true;
                }
                if (!s.has("port")) { s.put("port", 8765); dirty = true; }
                if (!s.has("lan")) { s.put("lan", false); dirty = true; }
            } catch (Exception ignored) {}
            if (dirty) save(c, o);
            return o;
        }
    }

    public static void save(Context c, JSONObject o) {
        synchronized (LOCK) {
            File f = stateFile(c);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            } catch (Exception e) {
                Log.e(TAG, "state save failed", e);
                return;
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
        }
    }

    public static JSONObject settings(Context c) {
        JSONObject o = load(c);
        JSONObject s = o.optJSONObject("settings");
        return s != null ? s : new JSONObject();
    }

    public static JSONObject saveSettings(Context c, JSONObject patch) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONObject s = o.optJSONObject("settings");
            if (s == null) { s = new JSONObject(); try { o.put("settings", s); } catch (Exception ignored) {} }
            try {
                for (java.util.Iterator<String> it = patch.keys(); it.hasNext(); ) {
                    String k = it.next();
                    s.put(k, patch.get(k));
                }
            } catch (Exception ignored) {}
            save(c, o);
            return s;
        }
    }

    public static JSONArray projects(Context c) {
        JSONObject o = load(c);
        JSONArray a = o.optJSONArray("projects");
        return a != null ? a : new JSONArray();
    }

    public static Project project(Context c, String id) {
        JSONArray a = projects(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) return Project.from(o);
        }
        return null;
    }

    public static void addProject(Context c, Project p) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONArray a = o.optJSONArray("projects");
            if (a == null) { a = new JSONArray(); try { o.put("projects", a); } catch (Exception ignored) {} }
            a.put(p.toJson());
            save(c, o);
        }
    }

    public static void updateProject(Context c, Project p) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONArray a = o.optJSONArray("projects");
            if (a == null) return;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x != null && p.id.equals(x.optString("id"))) {
                    try { a.put(i, p.toJson()); } catch (Exception ignored) {}
                    break;
                }
            }
            save(c, o);
        }
    }

    public static void removeProject(Context c, String id) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONArray a = o.optJSONArray("projects");
            if (a == null) return;
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x != null && !id.equals(x.optString("id"))) out.put(x);
            }
            try { o.put("projects", out); } catch (Exception ignored) {}
            save(c, o);
        }
    }

    public static JSONArray builds(Context c) {
        JSONObject o = load(c);
        JSONArray a = o.optJSONArray("builds");
        return a != null ? a : new JSONArray();
    }

    public static BuildRecord build(Context c, String id) {
        JSONArray a = builds(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) return BuildRecord.from(o);
        }
        return null;
    }

    public static void addBuild(Context c, BuildRecord b) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONArray a = o.optJSONArray("builds");
            if (a == null) { a = new JSONArray(); try { o.put("builds", a); } catch (Exception ignored) {} }
            JSONArray out = new JSONArray();
            out.put(b.toJson());
            for (int i = 0; i < a.length() && out.length() < 80; i++) out.put(a.optJSONObject(i));
            try { o.put("builds", out); } catch (Exception ignored) {}
            save(c, o);
        }
    }

    public static void updateBuild(Context c, BuildRecord b) {
        synchronized (LOCK) {
            JSONObject o = load(c);
            JSONArray a = o.optJSONArray("builds");
            if (a == null) return;
            boolean found = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x != null && b.id.equals(x.optString("id"))) {
                    try { a.put(i, b.toJson()); } catch (Exception ignored) {}
                    found = true;
                    break;
                }
            }
            if (!found) a.put(b.toJson());
            save(c, o);
        }
    }
}
