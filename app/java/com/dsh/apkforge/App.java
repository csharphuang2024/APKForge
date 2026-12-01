package com.dsh.apkforge;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class App extends Application {
    private static final String TAG = "APKForge";
    private static Context appContext;

    public static Context ctx() { return appContext; }

    public static File files() { return appContext.getFilesDir(); }

    public static File dir(String name) {
        File f = new File(files(), name);
        if (!f.exists() && !f.mkdirs()) Log.w(TAG, "mkdir failed: " + f);
        return f;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        appContext = this;
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                File f = new File(dir("logs"), "crash.txt");
                PrintWriter pw = new PrintWriter(new FileWriter(f, true));
                pw.println("=== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + " ===");
                e.printStackTrace(pw);
                pw.close();
            } catch (Throwable ignored) {}
            android.os.Process.killProcess(android.os.Process.myPid());
        });
        Log.i(TAG, "APKForge started, files=" + files());
    }
}
