package com.dsh.apkforge;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class GradleBuilder {
    private final Context context;
    private final Toolchain tc;
    private final Project project;
    private final ProjectSpec spec;
    private final BuildRecord record;
    private final BuildManager manager;
    private final File logFile;
    private final AtomicBoolean cancel;

    public GradleBuilder(Context c, Toolchain tc, Project p, ProjectSpec spec, BuildRecord r, BuildManager m, AtomicBoolean cancel) {
        this.context = c.getApplicationContext();
        this.tc = tc;
        this.project = p;
        this.spec = spec;
        this.record = r;
        this.manager = m;
        this.logFile = new File(r.logPath);
        this.cancel = cancel;
    }

    private void update(String step, int progress) {
        record.step = step;
        record.progress = progress;
        manager.update(record);
    }

    public void build() throws Exception {
        record.engine = "gradle";
        if (!tc.gradleReady()) throw new IOException("Gradle 工具链缺失，请重新导入包含 Gradle/SDK 的 toolchain.zip");
        File gradleHome = App.dir("gradle-home");
        File userHome = App.dir("gradle-user-home");
        new File(userHome, ".android").mkdirs();
        File init = new File(App.dir("gradle"), "init.gradle");
        writeInit(init);
        update("准备 Gradle 工程", 8);

        File lp = new File(spec.projectRoot, "local.properties");
        String oldLocal = lp.isFile() ? ProjectDetector.read(lp) : null;
        try {
            writeLocalProperties(lp);
            String task = (":".equals(spec.modulePath) ? ":" : spec.modulePath + ":") + "assembleDebug";
            update("Gradle 配置与依赖", 15);
            List<String> cmd = new ArrayList<>();
            cmd.add(tc.javaExe().getAbsolutePath());
            cmd.add("-Xmx1g");
            cmd.add("-Djava.io.tmpdir=" + tc.tmpDir().getAbsolutePath());
            cmd.add("-Duser.home=" + userHome.getAbsolutePath());
            cmd.add("-Djavax.net.ssl.trustStore=" + new File(tc.jvmDir(), "lib/security/cacerts").getAbsolutePath());
            cmd.add("-Dorg.gradle.native=false");
            cmd.add("-Dorg.gradle.appname=gradle");
            cmd.add("-Dorg.gradle.workers.max=2");
            cmd.add("-Dorg.gradle.jvmargs=-Xmx3g -Djava.io.tmpdir=" + tc.tmpDir().getAbsolutePath()
                    + " -Duser.home=" + userHome.getAbsolutePath()
                    + " -Djavax.net.ssl.trustStore=" + new File(tc.jvmDir(), "lib/security/cacerts").getAbsolutePath());
            cmd.add("-classpath");
            cmd.add(tc.gradleCliJar().getAbsolutePath());
            cmd.add("org.gradle.launcher.GradleMain");
            cmd.add("--no-daemon");
            cmd.add("--console=plain");
            cmd.add("-I");
            cmd.add(init.getAbsolutePath());
            cmd.add("-Pandroid.aapt2FromMavenOverride=" + tc.aapt2().getAbsolutePath());
            cmd.add("-Pandroid.useAndroidX=true");
            cmd.add("-Pkotlin.compiler.execution.strategy=in-process");
            cmd.add(task);

            java.util.Map<String, String> env = tc.env();
            env.put("ANDROID_HOME", tc.sdkDir().getAbsolutePath());
            env.put("ANDROID_SDK_ROOT", tc.sdkDir().getAbsolutePath());
            env.put("ANDROID_USER_HOME", new File(userHome, ".android").getAbsolutePath());
            env.put("ANDROID_PREFS_ROOT", userHome.getAbsolutePath());
            env.put("GRADLE_USER_HOME", gradleHome.getAbsolutePath());
            env.put("HOME", userHome.getAbsolutePath());
            env.put("TMPDIR", tc.tmpDir().getAbsolutePath());
            env.put("GRADLE_OPTS", "-Dorg.gradle.native=false");

            update("Gradle 构建中", 22);
            ProcessRunner.Result r = ProcessRunner.run(cmd, spec.projectRoot, env, logFile, null, 30L * 60 * 1000, cancel);
            if (r.cancelled) throw new IOException("cancelled");
            if (r.timedOut) throw new IOException("Gradle 构建超时");
            if (r.code != 0) throw new IOException("Gradle 构建失败 (exit " + r.code + ")，查看日志");
            update("收集 Gradle 产物", 90);
            File apk = findApk(spec.moduleDir);
            if (apk == null) throw new IOException("Gradle 构建成功但未找到 APK（" + new File(spec.moduleDir, "build/outputs/apk/debug") + "）");

            File artifact = new File(App.dir("artifacts"), record.id + ".apk");
            ZipUtil.copy(apk, artifact);
            record.apkPath = artifact.getAbsolutePath();
            record.apkSize = artifact.length();
            record.appId = spec.applicationId;
            record.status = "success";
            record.step = "Gradle 构建成功";
            record.progress = 100;
            logln("Gradle APK: " + apk);
            logln("APKForge 产物: " + artifact + " (" + artifact.length() + " bytes)");
            try {
                File out = new File(new File(project.path), "build/outputs/apk/debug");
                out.mkdirs();
                ZipUtil.copy(artifact, new File(out, project.name.replaceAll("[^A-Za-z0-9._-]", "_") + "-debug.apk"));
            } catch (Throwable ignored) {}
        } finally {
            if (oldLocal != null) {
                try (FileWriter fw = new FileWriter(lp)) { fw.write(oldLocal); } catch (Exception ignored) {}
            } else {
                //noinspection ResultOfMethodCallIgnored
                lp.delete();
            }
        }
    }

    private void writeLocalProperties(File f) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (f.isFile()) {
            for (String line : ProjectDetector.read(f).split("\n")) {
                if (!line.trim().startsWith("sdk.dir=")) sb.append(line).append('\n');
            }
        }
        sb.append("sdk.dir=").append(tc.sdkDir().getAbsolutePath()).append('\n');
        try (FileWriter fw = new FileWriter(f)) { fw.write(sb.toString()); }
    }

    private void writeInit(File f) throws IOException {
        String init = "beforeSettings { settings ->\n"
                + "  settings.pluginManagement.repositories {\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/google') }\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/public') }\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/gradle-plugin') }\n"
                + "    google()\n"
                + "    mavenCentral()\n"
                + "  }\n"
                + "  settings.dependencyResolutionManagement.repositories {\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/google') }\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/public') }\n"
                + "    google()\n"
                + "    mavenCentral()\n"
                + "  }\n"
                + "}\n"
                + "allprojects {\n"
                + "  buildscript.repositories {\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/google') }\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/public') }\n"
                + "  }\n"
                + "  repositories {\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/google') }\n"
                + "    maven { url = uri('https://maven.aliyun.com/repository/public') }\n"
                + "  }\n"
                + "}\n";
        try (PrintWriter pw = new PrintWriter(f)) { pw.print(init); }
    }

    private File findApk(File module) {
        File dir = new File(module, "build/outputs/apk/debug");
        File best = newest(dir);
        if (best != null) return best;
        File base = new File(module, "build/outputs/apk");
        File[] dirs = base.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                best = newest(d);
                if (best != null) return best;
            }
        }
        return null;
    }

    private File newest(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File[] files = dir.listFiles((d, n) -> n.endsWith(".apk"));
        if (files == null || files.length == 0) return null;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return files[0];
    }

    private void logln(String s) {
        try (FileWriter fw = new FileWriter(logFile, true); PrintWriter pw = new PrintWriter(fw)) {
            pw.println("[APKForge] " + s);
        } catch (Exception ignored) {}
    }
}
