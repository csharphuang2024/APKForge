package com.dsh.apkforge;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;

public class ToolchainInstaller {
    private static final String TAG = "APKForge";
    private static volatile boolean importing = false;
    private static volatile int progress = 0;
    private static volatile String message = "";
    private static volatile String lastError = "";

    public static File defaultZip(Context c) {
        File a = new File(Environment.getExternalStorageDirectory(), "Download/APKForge/toolchain.zip");
        if (a.isFile()) return a;
        return new File(c.getExternalFilesDir(null), "toolchain.zip");
    }

    public static JSONObject status(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("importing", importing);
            o.put("progress", progress);
            o.put("message", message);
            o.put("error", lastError);
            o.put("zip", defaultZip(c).getAbsolutePath());
        } catch (Exception ignored) {}
        return o;
    }

    public static synchronized void importZip(Context context, File zip) {
        if (importing) return;
        importing = true;
        progress = 0;
        lastError = "";
        message = "准备导入";
        new Thread(() -> {
            File tmp = new File(context.getFilesDir(), "toolchain.new");
            File old = new File(context.getFilesDir(), "toolchain.old");
            File dst = new File(context.getFilesDir(), "toolchain");
            try {
                if (zip == null || !zip.isFile()) throw new Exception("工具链包不存在: " + zip);
                message = "解压工具链包";
                progress = 5;
                ZipUtil.delete(tmp);
                tmp.mkdirs();
                ZipUtil.unzip(zip, tmp);
                progress = 65;

                // Accept either root files directly or a single toolchain/ wrapper.
                File root = tmp;
                File usr = new File(root, "usr");
                if (!usr.isDirectory()) {
                    File[] list = tmp.listFiles();
                    if (list != null) for (File f : list) {
                        if (f.isDirectory() && new File(f, "usr").isDirectory()) { root = f; usr = new File(f, "usr"); break; }
                    }
                }
                if (!new File(usr, "bin/aapt2").isFile()) throw new Exception("工具链包缺少 usr/bin/aapt2");
                if (!new File(root, "android.jar").isFile()) throw new Exception("工具链包缺少 android.jar");
                if (!new File(root, "debug.keystore").isFile()) throw new Exception("工具链包缺少 debug.keystore");
                message = "设置执行权限";
                progress = 75;
                chmodTree(new File(usr, "bin"));
                File jvm = new File(usr, "lib/jvm");
                File[] jvms = jvm.listFiles();
                if (jvms != null) for (File j : jvms) {
                    chmodTree(new File(j, "bin"));
                    File helper = new File(j, "lib/jspawnhelper");
                    if (helper.isFile()) helper.setExecutable(true, false);
                    File jexec = new File(j, "lib/jexec");
                    if (jexec.isFile()) jexec.setExecutable(true, false);
                }
                chmodTree(new File(usr, "libexec"));
                chmodTree(new File(root, "sdk/build-tools/34.0.0"));
                chmodTree(new File(root, "sdk/platform-tools"));
                chmodTree(new File(usr, "opt/kotlin/bin"));
                progress = 85;

                message = "切换工具链";
                ZipUtil.delete(old);
                if (dst.exists() && !dst.renameTo(old)) throw new Exception("无法替换旧工具链");
                if (!root.renameTo(dst)) {
                    ZipUtil.copy(root, dst);
                    ZipUtil.delete(root);
                }
                ZipUtil.delete(old);
                ZipUtil.delete(tmp);
                Toolchain.invalidateSize();
                progress = 100;
                message = "工具链已就绪";
                Log.i(TAG, "toolchain installed at " + dst);
            } catch (Throwable t) {
                lastError = String.valueOf(t.getMessage());
                message = "导入失败";
                progress = 100;
                Log.e(TAG, "toolchain import failed", t);
                ZipUtil.delete(tmp);
            } finally {
                importing = false;
            }
        }, "toolchain-import").start();
    }

    private static void chmodTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) for (File x : list) chmodTree(x);
        } else {
            f.setExecutable(true, false);
            f.setReadable(true, false);
        }
    }
}
