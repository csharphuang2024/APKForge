package com.dsh.apkforge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ProjectDetector {
    private static final Pattern MANIFEST_PKG = Pattern.compile("package\\s*=\\s*[\"']([^\"']+)[\"']");

    public static ProjectSpec detect(File path) throws IOException {
        if (path == null || !path.isDirectory()) throw new IOException("项目目录不存在: " + path);
        File root = path.getCanonicalFile();
        JSONObject box = readJson(new File(root, "buildbox.json"));

        File module = null;
        if (box != null && box.optString("module", "").length() > 0) {
            module = new File(root, box.optString("module"));
        }
        if (module == null || !module.isDirectory()) module = findModule(root);

        JSONObject moduleBox = box;
        if (moduleBox == null) moduleBox = readJson(new File(module, "buildbox.json"));

        ProjectSpec s = new ProjectSpec();
        s.projectRoot = root;
        s.moduleDir = module;
        s.name = root.getName();

        // Gradle values first, buildbox.json overrides them.
        File gradle = null;
        for (String n : new String[]{"build.gradle.kts", "build.gradle"}) {
            File f = new File(module, n);
            if (f.isFile()) { gradle = f; break; }
        }
        String gradleText = gradle == null ? "" : read(gradle);
        String namespace = find(gradleText, "namespace\\s*=?\\s*[\"']([^\"']+)[\"']");
        String appId = find(gradleText, "applicationId\\s*=?\\s*[\"']([^\"']+)[\"']");
        int code = parseInt(find(gradleText, "versionCode\\s*=?\\s*(\\d+)"), 1);
        String vname = find(gradleText, "versionName\\s*=?\\s*[\"']([^\"']+)[\"']");
        int minSdk = parseInt(find(gradleText, "minSdk(?:Version)?\\s*=?\\s*(\\d+)"), 26);
        int targetSdk = parseInt(find(gradleText, "targetSdk(?:Version)?\\s*=?\\s*(\\d+)"), 35);
        int compileSdk = parseInt(find(gradleText, "compileSdk(?:Version)?\\s*=?\\s*(\\d+)"), 35);

        File defaultManifest = new File(module, "src/main/AndroidManifest.xml");
        if (!defaultManifest.isFile()) defaultManifest = new File(module, "AndroidManifest.xml");
        s.manifest = defaultManifest;
        String manifestPkg = "";
        if (defaultManifest.isFile()) {
            Matcher m = MANIFEST_PKG.matcher(read(defaultManifest));
            if (m.find()) manifestPkg = m.group(1);
        }

        s.namespace = namespace != null ? namespace : manifestPkg;
        s.applicationId = appId != null ? appId : (!manifestPkg.isEmpty() ? manifestPkg : s.namespace);
        if (s.applicationId == null || s.applicationId.isEmpty()) s.applicationId = "com.example.app";
        s.versionCode = code;
        s.versionName = vname != null ? vname : "1.0";
        s.minSdk = minSdk;
        s.targetSdk = targetSdk;
        s.compileSdk = compileSdk;
        File rootSettings = new File(root, "settings.gradle.kts").isFile() ? new File(root, "settings.gradle.kts") : new File(root, "settings.gradle");
        File rootBuild = new File(root, "build.gradle.kts").isFile() ? new File(root, "build.gradle.kts") : new File(root, "build.gradle");
        s.gradleProject = rootSettings.isFile() || (rootBuild.isFile() && readQuiet(rootBuild).contains("com.android.application"))
                || (gradle != null && readQuiet(gradle).contains("com.android.application"));
        if (module.equals(root)) s.modulePath = ":";
        else s.modulePath = ":" + root.toURI().relativize(module.toURI()).getPath().replace("/", ":").replaceAll(":$", "");

        s.resDir = new File(module, "src/main/res");
        s.assetsDir = new File(module, "src/main/assets");
        s.libsDir = new File(module, "libs");
        s.jniDir = new File(module, "src/main/jniLibs");
        addDir(s.javaDirs, new File(module, "src/main/java"));
        addDir(s.kotlinDirs, new File(module, "src/main/kotlin"));

        if (moduleBox != null) {
            s.name = moduleBox.optString("name", s.name);
            s.applicationId = moduleBox.optString("applicationId", s.applicationId);
            s.namespace = moduleBox.optString("namespace", s.namespace);
            s.versionCode = moduleBox.optInt("versionCode", s.versionCode);
            s.versionName = moduleBox.optString("versionName", s.versionName);
            s.minSdk = moduleBox.optInt("minSdk", s.minSdk);
            s.targetSdk = moduleBox.optInt("targetSdk", s.targetSdk);
            s.compileSdk = moduleBox.optInt("compileSdk", s.compileSdk);
            s.engine = moduleBox.optString("engine", s.engine);
            String mf = moduleBox.optString("manifest", "");
            if (!mf.isEmpty()) s.manifest = resolve(root, mf);
            String rd = moduleBox.optString("res", "");
            if (!rd.isEmpty()) s.resDir = resolve(root, rd);
            String ad = moduleBox.optString("assets", "");
            if (!ad.isEmpty()) s.assetsDir = resolve(root, ad);
            String ld = moduleBox.optString("libs", "");
            if (!ld.isEmpty()) s.libsDir = resolve(root, ld);
            s.javaDirs.clear();
            addList(s.javaDirs, root, moduleBox.opt("java"));
            if (s.javaDirs.isEmpty()) addDir(s.javaDirs, new File(module, "src/main/java"));
            s.kotlinDirs.clear();
            addList(s.kotlinDirs, root, moduleBox.opt("kotlin"));
            if (s.kotlinDirs.isEmpty()) addDir(s.kotlinDirs, new File(module, "src/main/kotlin"));
        }

        // Flat-layout fallback: manifest/res/java/kotlin directly under the project root.
        if (s.resDir == null || !s.resDir.isDirectory()) {
            File r = new File(module, "res");
            if (r.isDirectory()) s.resDir = r;
        }
        if (s.assetsDir == null || !s.assetsDir.isDirectory()) {
            File a = new File(module, "assets");
            if (a.isDirectory()) s.assetsDir = a;
        }
        if (s.libsDir == null || !s.libsDir.isDirectory()) {
            File l = new File(module, "libs");
            if (l.isDirectory()) s.libsDir = l;
        }
        if (s.javaDirs.isEmpty()) addDir(s.javaDirs, new File(module, "java"));
        if (s.kotlinDirs.isEmpty()) addDir(s.kotlinDirs, new File(module, "kotlin"));

        if (s.manifest == null || !s.manifest.isFile()) {
            throw new IOException("未找到 AndroidManifest.xml（支持 src/main/AndroidManifest.xml 或 buildbox.json 指定）");
        }
        if (s.javaDirs.isEmpty() && s.kotlinDirs.isEmpty()) {
            throw new IOException("未找到 Java/Kotlin 源码目录（src/main/java 或 src/main/kotlin）");
        }
        // Kotlin can live in src/main/java; builder scans there too.
        return s;
    }

    private static File resolve(File root, String p) {
        File f = new File(p);
        return f.isAbsolute() ? f : new File(root, p);
    }

    private static void addList(List<File> out, File root, Object v) {
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) addDir(out, resolve(root, a.optString(i)));
        } else if (v instanceof String) {
            addDir(out, resolve(root, (String) v));
        }
    }

    private static void addDir(List<File> out, File f) {
        if (f != null && f.isDirectory()) out.add(f);
    }

    private static File findModule(File root) {
        File direct = new File(root, "src/main/AndroidManifest.xml");
        if (direct.isFile()) return root;
        for (String p : new String[]{"app", "android/app", "android", "app/app"}) {
            File m = new File(root, p);
            if (new File(m, "src/main/AndroidManifest.xml").isFile()) return m;
        }
        final List<File> found = new ArrayList<>();
        walk(root, 0, found);
        if (found.isEmpty()) return root;
        Collections.sort(found, (a, b) -> a.getAbsolutePath().length() - b.getAbsolutePath().length());
        for (File m : found) {
            File g = new File(m, "build.gradle.kts");
            if (!g.isFile()) g = new File(m, "build.gradle");
            if (g.isFile() && readQuiet(g).contains("com.android.application")) return m;
        }
        return found.get(0);
    }

    private static void walk(File dir, int depth, List<File> out) {
        if (depth > 3 || dir == null || !dir.isDirectory()) return;
        String n = dir.getName();
        if (n.equals(".git") || n.equals("build") || n.equals(".gradle") || n.equals("node_modules")) return;
        if (new File(dir, "src/main/AndroidManifest.xml").isFile()) {
            out.add(dir);
            return;
        }
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) if (f.isDirectory()) walk(f, depth + 1, out);
    }

    public static JSONObject readJson(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            return new JSONObject(read(f));
        } catch (Exception e) {
            return null;
        }
    }

    public static String read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 8 * 1024 * 1024L)];
            int n = in.read(b);
            return new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
        }
    }

    private static String readQuiet(File f) {
        try { return read(f); } catch (Exception e) { return ""; }
    }

    private static String find(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static int parseInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
