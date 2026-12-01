package com.dsh.apkforge;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Toolchain {
    public static final String VERSION = "1.0";
    private final Context context;
    private final File root;
    private static long sizeCache = 0;
    public static void invalidateSize() { sizeCache = 0; }

    public Toolchain(Context c) {
        this.context = c.getApplicationContext();
        this.root = new File(c.getFilesDir(), "toolchain");
    }

    public File root() { return root; }
    public File usr() { return new File(root, "usr"); }

    public File jvmDir() {
        File jvm = new File(usr(), "lib/jvm");
        if (!jvm.isDirectory()) return new File(usr(), "lib/jvm/java-21-openjdk");
        File[] list = jvm.listFiles();
        if (list != null) {
            for (File f : list) if (f.isDirectory() && f.getName().contains("21")) return f;
            for (File f : list) if (f.isDirectory()) return f;
        }
        return new File(jvm, "java-21-openjdk");
    }

    public File javaExe() { return new File(jvmDir(), "bin/java"); }
    public File javacExe() { return new File(jvmDir(), "bin/javac"); }
    public File jarExe() { return new File(jvmDir(), "bin/jar"); }
    public File aapt2() { return new File(usr(), "bin/aapt2"); }
    public File d8Jar() { return new File(usr(), "share/java/d8.jar"); }
    public File apksignerJar() { return new File(usr(), "share/java/apksigner.jar"); }
    public File kotlinLib() { return new File(usr(), "opt/kotlin/lib"); }
    public File kotlinCompilerJar() { return new File(kotlinLib(), "kotlin-compiler.jar"); }
    public File kotlinStdlibJar() { return new File(kotlinLib(), "kotlin-stdlib.jar"); }
    public File kotlinReflectJar() { return new File(kotlinLib(), "kotlin-reflect.jar"); }
    public File androidJar() { return new File(root, "android.jar"); }
    public File keystore() { return new File(root, "debug.keystore"); }
    public File gradleDir() { return new File(root, "gradle"); }
    public File gradleCliJar() { return new File(gradleDir(), "lib/gradle-gradle-cli-main-8.11.1.jar"); }
    public File sdkDir() { return new File(root, "sdk"); }

    public boolean gradleReady() {
        return gradleCliJar().isFile()
                && new File(sdkDir(), "platforms/android-35/android.jar").isFile()
                && new File(sdkDir(), "build-tools/34.0.0/aapt2").isFile();
    }

    public boolean isReady() { return missing().isEmpty(); }

    public List<String> missing() {
        List<String> m = new ArrayList<>();
        check(m, javaExe(), "JDK java");
        check(m, javacExe(), "JDK javac");
        check(m, aapt2(), "aapt2");
        check(m, d8Jar(), "d8.jar");
        check(m, apksignerJar(), "apksigner.jar");
        check(m, kotlinCompilerJar(), "Kotlin compiler");
        check(m, kotlinStdlibJar(), "Kotlin stdlib");
        check(m, androidJar(), "android.jar");
        check(m, keystore(), "debug.keystore");
        return m;
    }

    private void check(List<String> m, File f, String label) {
        if (!f.isFile()) m.add(label + " 缺少 (" + f.getAbsolutePath() + ")");
    }

    public Map<String, String> env() {
        Map<String, String> env = new HashMap<>();
        File j = jvmDir();
        String path = usr().getAbsolutePath() + "/bin:" + new File(j, "bin").getAbsolutePath() + ":/system/bin:/system/xbin";
        env.put("PATH", path);
        env.put("JAVA_HOME", j.getAbsolutePath());
        env.put("LD_LIBRARY_PATH", new File(j, "lib").getAbsolutePath() + ":" + new File(j, "lib/server").getAbsolutePath() + ":" + new File(usr(), "lib").getAbsolutePath());
        env.put("HOME", context.getFilesDir().getAbsolutePath());
        env.put("TMPDIR", tmpDir().getAbsolutePath());
        env.put("LANG", "C.UTF-8");
        env.put("LC_ALL", "C.UTF-8");
        return env;
    }

    public File tmpDir() {
        File f = new File(context.getCacheDir(), "tmp");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public List<String> javaCommand() {
        List<String> cmd = new ArrayList<>();
        cmd.add(javaExe().getAbsolutePath());
        cmd.add("-Djava.io.tmpdir=" + tmpDir().getAbsolutePath());
        cmd.add("-Duser.home=" + context.getFilesDir().getAbsolutePath());
        return cmd;
    }

    public String version() {
        try {
            ProcessBuilder pb = new ProcessBuilder(aapt2().getAbsolutePath(), "version");
            pb.environment().putAll(env());
            Process p = pb.redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            p.waitFor();
            return line == null ? "unknown" : line;
        } catch (Exception e) {
            return "unknown";
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("ready", isReady());
            o.put("root", root.getAbsolutePath());
            o.put("missing", new org.json.JSONArray(missing()));
            o.put("aapt2", version());
            o.put("jdk", javaExe().isFile());
            o.put("kotlin", kotlinCompilerJar().isFile());
            o.put("androidJar", androidJar().isFile());
            o.put("gradle", gradleReady());
            o.put("sdk", new File(sdkDir(), "platforms/android-35/android.jar").isFile());
            if (sizeCache == 0) sizeCache = dirSize(root);
            o.put("bytes", sizeCache);
        } catch (Exception ignored) {}
        return o;
    }

    public static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long s = 0;
        File[] list = f.listFiles();
        if (list != null) for (File x : list) s += dirSize(x);
        return s;
    }
}
