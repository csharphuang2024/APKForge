package com.dsh.apkforge;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class Builder implements Runnable {
    private static final String TAG = "APKForge";
    private final Context context;
    private final Toolchain tc;
    private final Project project;
    private final BuildRecord record;
    private final BuildManager manager;
    private final boolean clean;
    private final boolean install;
    private final AtomicBoolean cancel;
    private File logFile;
    private File work;
    private PrintWriter log;

    public Builder(Context c, Toolchain tc, Project p, BuildRecord r, BuildManager m, boolean clean, boolean install, AtomicBoolean cancel) {
        this.context = c.getApplicationContext();
        this.tc = tc;
        this.project = p;
        this.record = r;
        this.manager = m;
        this.clean = clean;
        this.install = install;
        this.cancel = cancel;
    }

    public void cancel() {
        if (cancel != null) cancel.set(true);
    }

    private void update(String step, int progress) {
        record.step = step;
        record.progress = progress;
        manager.update(record);
    }

    private void logln(String s) {
        String line = "[" + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "] " + s;
        if (log != null) { log.println(line); log.flush(); }
        Log.i(TAG, line);
    }

    private void exec(List<String> cmd, long timeoutMs) throws Exception {
        if (cancel != null && cancel.get()) throw new CancelledException();
        ProcessRunner.Result r = ProcessRunner.run(cmd, work, tc.env(), logFile, null, timeoutMs, cancel);
        if (r.cancelled) throw new CancelledException();
        if (r.timedOut) throw new IOException("命令执行超时: " + cmd.get(0));
        if (r.code != 0) throw new IOException("命令失败(exit " + r.code + "): " + cmd.get(0) + " " + cmd.get(1));
    }

    private void checkCancel() throws CancelledException {
        if (cancel != null && cancel.get()) throw new CancelledException();
    }

    @Override
    public void run() {
        try {
            record.status = "running";
            record.startedAt = System.currentTimeMillis();
            logFile = new File(record.logPath);
            File parent = logFile.getParentFile();
            if (parent != null) parent.mkdirs();
            log = new PrintWriter(new FileWriter(logFile, false));
            logln("APKForge 本地构建开始");
            logln("项目: " + project.name + " (" + project.path + ")");
            logln("设备: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE + " / API " + android.os.Build.VERSION.SDK_INT);
            update("检查工具链", 2);
            if (!tc.isReady()) throw new IOException("工具链未就绪，请先在设置中导入 toolchain.zip。缺少: " + tc.missing());
            logln("工具链: " + tc.root());
            logln(tc.version());

            update("分析项目结构", 5);
            ProjectSpec spec = ProjectDetector.detect(new File(project.path));
            record.appId = spec.applicationId;
            project.appId = spec.applicationId;
            logln("模块: " + spec.moduleDir);
            logln("applicationId: " + spec.applicationId + "  version: " + spec.versionName + " (" + spec.versionCode + ")");
            logln("SDK: min " + spec.minSdk + " / target " + spec.targetSdk + " / compile " + spec.compileSdk);
            String use = record.engine == null || record.engine.isEmpty() ? "auto" : record.engine;
            if ("auto".equals(use)) use = spec.gradleProject ? "gradle" : "lite";
            record.engine = use;
            logln("构建引擎: " + ("gradle".equals(use) ? "Gradle + AGP" : "APKForge Lite"));
            if ("gradle".equals(use)) {
                checkCancel();
                new GradleBuilder(context, tc, project, spec, record, manager, cancel).build();
                if (install) {
                    try { record.installStatus = Installer.install(context, new File(record.apkPath), record.id); }
                    catch (Throwable t) { record.installStatus = "error: " + t.getMessage(); logln("安装失败: " + t); }
                }
                return;
            }
            checkCancel();

            work = new File(App.dir("work"), record.id);
            if (work.exists()) ZipUtil.delete(work);
            if (!work.mkdirs()) throw new IOException("无法创建构建目录");
            File resWork = new File(work, "res");
            File assetsWork = new File(work, "assets");
            File jniWork = new File(work, "jni");
            File libsWork = new File(work, "libs");
            File gen = new File(work, "gen");
            File classes = new File(work, "classes");
            File dex = new File(work, "dex");
            File tmp = new File(work, "tmp");
            resWork.mkdirs(); assetsWork.mkdirs(); jniWork.mkdirs(); libsWork.mkdirs();
            gen.mkdirs(); classes.mkdirs(); dex.mkdirs(); tmp.mkdirs();
            logln("工作目录: " + work);

            update("合并资源与依赖", 10);
            List<File> jars = new ArrayList<>();
            if (spec.libsDir != null && spec.libsDir.isDirectory()) {
                File[] libs = spec.libsDir.listFiles();
                if (libs != null) for (File f : libs) {
                    if (f.getName().endsWith(".jar")) { jars.add(f); logln("本地 JAR: " + f.getName()); }
                    else if (f.getName().endsWith(".aar")) {
                        File cj = new File(libsWork, f.getName().replace(".aar", "-classes.jar"));
                        logln("本地 AAR: " + f.getName());
                        ZipUtil.extractAar(f, cj, resWork, assetsWork, jniWork);
                        jars.add(cj);
                    }
                }
            }
            if (spec.resDir != null && spec.resDir.isDirectory()) ZipUtil.copy(spec.resDir, resWork);
            if (spec.assetsDir != null && spec.assetsDir.isDirectory()) ZipUtil.copy(spec.assetsDir, assetsWork);
            if (spec.jniDir != null && spec.jniDir.isDirectory()) ZipUtil.copy(spec.jniDir, jniWork);

            update("编译资源", 18);
            File resZip = new File(work, "res.zip");
            List<String> compile = new ArrayList<>();
            compile.add(tc.aapt2().getAbsolutePath());
            compile.add("compile");
            compile.add("--dir");
            compile.add(resWork.getAbsolutePath());
            compile.add("-o");
            compile.add(resZip.getAbsolutePath());
            if (countFiles(resWork) > 0) {
                logln("aapt2 compile: " + countFiles(resWork) + " 个资源文件");
                exec(compile, 180000);
            } else {
                logln("没有 res 资源，跳过 compile");
            }
            checkCancel();

            update("生成 R.java 与资源表", 28);
            File manifest = new File(work, "AndroidManifest.xml");
            String mf = ProjectDetector.read(spec.manifest);
            mf = mf.replace("${applicationId}", spec.applicationId);
            if (mf.matches("(?s).*<manifest[^>]*\\bpackage\\s*=.*")) {
                mf = mf.replaceAll("(<manifest[^>]*?\\bpackage\\s*=\\s*\")[^\"]*(\")", "$1" + spec.applicationId + "$2");
            } else {
                mf = mf.replaceFirst("<manifest", "<manifest package=\"" + spec.applicationId + "\"");
            }
            try (FileWriter fw = new FileWriter(manifest)) { fw.write(mf); }
            File baseApk = new File(work, "base.apk");
            List<String> link = new ArrayList<>();
            link.add(tc.aapt2().getAbsolutePath());
            link.add("link");
            link.add("-o"); link.add(baseApk.getAbsolutePath());
            link.add("-I"); link.add(tc.androidJar().getAbsolutePath());
            link.add("--manifest"); link.add(manifest.getAbsolutePath());
            link.add("--java"); link.add(gen.getAbsolutePath());
            link.add("--min-sdk-version"); link.add(String.valueOf(spec.minSdk));
            link.add("--target-sdk-version"); link.add(String.valueOf(spec.targetSdk));
            link.add("--version-code"); link.add(String.valueOf(spec.versionCode));
            link.add("--version-name"); link.add(spec.versionName);
            link.add("--auto-add-overlay");
            if (resZip.isFile()) link.add(resZip.getAbsolutePath());
            if (countFiles(assetsWork) > 0) { link.add("-A"); link.add(assetsWork.getAbsolutePath()); }
            exec(link, 180000);
            checkCancel();

            List<File> rJava = ZipUtil.listFiles(gen, "R.java");
            List<File> javaFiles = new ArrayList<>(rJava);
            for (File d : spec.javaDirs) javaFiles.addAll(ZipUtil.listFiles(d, ".java"));
            List<File> kotlinFiles = new ArrayList<>();
            for (File d : spec.kotlinDirs) kotlinFiles.addAll(ZipUtil.listFiles(d, ".kt"));
            for (File d : spec.javaDirs) kotlinFiles.addAll(ZipUtil.listFiles(d, ".kt"));
            logln("源码: " + javaFiles.size() + " Java, " + kotlinFiles.size() + " Kotlin");

            update("编译 Java 壳与 R", 32);
            if (!rJava.isEmpty()) {
                java.util.List<String> rj = new ArrayList<>();
                rj.add(tc.javacExe().getAbsolutePath());
                rj.add("-source"); rj.add("17");
                rj.add("-target"); rj.add("17");
                rj.add("-classpath"); rj.add(tc.androidJar().getAbsolutePath());
                rj.add("-d"); rj.add(classes.getAbsolutePath());
                for (File f : rJava) rj.add(f.getAbsolutePath());
                exec(rj, 180000);
            }

            update("编译 Kotlin", 40);
            if (!kotlinFiles.isEmpty()) {
                if (!tc.kotlinCompilerJar().isFile()) throw new IOException("Kotlin 编译器缺失");
                List<String> cp = new ArrayList<>();
                cp.add(tc.androidJar().getAbsolutePath());
                cp.add(classes.getAbsolutePath());
                cp.add(tc.kotlinStdlibJar().getAbsolutePath());
                for (File j : jars) cp.add(j.getAbsolutePath());
                List<String> kc = tc.javaCommand();
                kc.add("-Xmx1536m");
                kc.add("-cp"); kc.add(tc.kotlinLib().getAbsolutePath() + "/*");
                kc.add("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler");
                kc.add("-classpath"); kc.add(join(cp));
                kc.add("-d"); kc.add(classes.getAbsolutePath());
                kc.add("-jvm-target"); kc.add("17");
                kc.add("-no-stdlib");
                kc.add("-no-reflect");
                kc.add("-nowarn");
                String roots = joinPaths(spec.javaDirs) + (spec.javaDirs.isEmpty() ? "" : ",") + gen.getAbsolutePath();
                kc.add("-Xjava-source-roots=" + roots);
                for (File f : kotlinFiles) kc.add(f.getAbsolutePath());
                exec(kc, 300000);
            }
            checkCancel();

            update("编译 Java", 52);
            if (!javaFiles.isEmpty()) {
                File arg = new File(work, "javac.args");
                try (PrintWriter pw = new PrintWriter(arg)) {
                    for (File f : javaFiles) pw.println(f.getAbsolutePath().replace("\\", "/"));
                }
                List<String> jc = new ArrayList<>();
                jc.add(tc.javacExe().getAbsolutePath());
                jc.add("-source"); jc.add("17");
                jc.add("-target"); jc.add("17");
                jc.add("-encoding"); jc.add("UTF-8");
                jc.add("-classpath"); jc.add(tc.androidJar().getAbsolutePath() + File.pathSeparator + classes.getAbsolutePath() + File.pathSeparator + joinFiles(jars));
                jc.add("-d"); jc.add(classes.getAbsolutePath());
                jc.add("@" + arg.getAbsolutePath());
                exec(jc, 300000);
            }
            checkCancel();

            update("打包 classes.dex", 66);
            File classesJar = new File(work, "classes.jar");
            List<String> jarCmd = new ArrayList<>();
            jarCmd.add(tc.jarExe().getAbsolutePath());
            jarCmd.add("cf"); jarCmd.add(classesJar.getAbsolutePath());
            jarCmd.add("-C"); jarCmd.add(classes.getAbsolutePath());
            jarCmd.add(".");
            exec(jarCmd, 120000);
            List<String> d8 = tc.javaCommand();
            d8.add("-Xmx2048m");
            d8.add("-cp"); d8.add(tc.d8Jar().getAbsolutePath());
            d8.add("com.android.tools.r8.D8");
            d8.add("--min-api"); d8.add(String.valueOf(spec.minSdk));
            d8.add("--lib"); d8.add(tc.androidJar().getAbsolutePath());
            d8.add("--output"); d8.add(dex.getAbsolutePath());
            d8.add(classesJar.getAbsolutePath());
            if (!kotlinFiles.isEmpty()) d8.add(tc.kotlinStdlibJar().getAbsolutePath());
            for (File j : jars) d8.add(j.getAbsolutePath());
            exec(d8, 300000);
            File[] dexFiles = dex.listFiles((dir, name) -> name.endsWith(".dex"));
            if (dexFiles == null || dexFiles.length == 0) throw new IOException("D8 未生成 classes.dex");
            java.util.Arrays.sort(dexFiles, Comparator.comparing(File::getName));
            checkCancel();

            update("合并 APK", 78);
            File unsigned = new File(work, "unsigned.apk");
            ZipUtil.addToApk(baseApk, unsigned, java.util.Arrays.asList(dexFiles), jniWork);

            update("签名 APK", 88);
            File signed = new File(work, "signed.apk");
            List<String> sign = tc.javaCommand();
            sign.add("-Xmx1024m");
            sign.add("-jar"); sign.add(tc.apksignerJar().getAbsolutePath());
            sign.add("sign");
            sign.add("--ks"); sign.add(tc.keystore().getAbsolutePath());
            sign.add("--ks-pass"); sign.add("pass:android");
            sign.add("--key-pass"); sign.add("pass:android");
            sign.add("--out"); sign.add(signed.getAbsolutePath());
            sign.add(unsigned.getAbsolutePath());
            exec(sign, 180000);

            update("保存产物", 95);
            File artifact = new File(App.dir("artifacts"), record.id + ".apk");
            ZipUtil.copy(signed, artifact);
            record.apkPath = artifact.getAbsolutePath();
            record.apkSize = artifact.length();
            try {
                File outDir = new File(new File(project.path), "build/outputs/apk/" + record.variant);
                outDir.mkdirs();
                File named = new File(outDir, project.name.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + record.variant + ".apk");
                ZipUtil.copy(artifact, named);
                logln("项目产物: " + named);
            } catch (Throwable t) {
                logln("无法写入项目 build 目录: " + t.getMessage());
            }
            logln("APK: " + artifact + " (" + artifact.length() + " bytes)");
            record.status = "success";
            record.step = "构建成功";
            record.progress = 100;
            if (install) {
                try {
                    record.installStatus = Installer.install(context, artifact, record.id);
                } catch (Throwable t) {
                    record.installStatus = "error: " + t.getMessage();
                    logln("安装失败: " + t);
                }
            }
            manager.update(record);
        } catch (CancelledException e) {
            record.status = "cancelled";
            record.step = "已取消";
            record.error = "用户取消了构建";
            logln("构建已取消");
        } catch (Throwable t) {
            record.status = "failed";
            record.step = "构建失败";
            record.error = String.valueOf(t.getMessage());
            Log.e(TAG, "build failed", t);
            logln("构建失败: " + t);
            if (log != null) t.printStackTrace(log);
        } finally {
            if (log != null) log.close();
            manager.finish(record);
        }
    }

    private static class CancelledException extends Exception {}

    private static int countFiles(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return 1;
        int n = 0;
        File[] list = f.listFiles();
        if (list != null) for (File x : list) n += countFiles(x);
        return n;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(File.pathSeparator);
            sb.append(s);
        }
        return sb.toString();
    }

    private static String joinFiles(List<File> list) {
        StringBuilder sb = new StringBuilder();
        for (File f : list) {
            if (sb.length() > 0) sb.append(File.pathSeparator);
            sb.append(f.getAbsolutePath());
        }
        return sb.toString();
    }

    private static String joinPaths(List<File> list) {
        StringBuilder sb = new StringBuilder();
        for (File f : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(f.getAbsolutePath());
        }
        return sb.toString();
    }
}
