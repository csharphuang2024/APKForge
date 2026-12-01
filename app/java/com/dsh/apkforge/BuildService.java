package com.dsh.apkforge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.graphics.PixelFormat;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

public class BuildService extends Service implements BuildManager.Listener {
    private static final String CHANNEL = "apkforge";
    private static final int NOTIFY = 41;
    private BuildManager manager;
    private PowerManager.WakeLock wakeLock;
    private View overlay;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, BuildService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFY, notify("本地构建引擎运行中", "MCP 与编译服务已就绪"));
        manager = BuildManager.get(this);
        manager.addListener(this);
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "APKForge:build");
            wakeLock.acquire();
        } catch (Throwable ignored) {}
        addOverlay();
        McpServer.get(this).start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        McpServer.get(this).start();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (manager != null) manager.removeListener(this);
        if (wakeLock != null) { try { wakeLock.release(); } catch (Throwable ignored) {} wakeLock = null; }
        removeOverlay();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onBuild(BuildRecord b) {
        String title = "构建中 · " + b.projectName;
        String text = b.step + " " + b.progress + "%";
        if ("success".equals(b.status)) { title = "构建成功 · " + b.projectName; text = b.apkPath; }
        else if ("failed".equals(b.status)) { title = "构建失败 · " + b.projectName; text = b.error; }
        else if ("cancelled".equals(b.status)) { title = "已取消 · " + b.projectName; text = b.step; }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIFY, notify(title, text));
    }

    private void addOverlay() {
        try {
            if (!Settings.canDrawOverlays(this)) return;
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            View v = new View(this);
            v.setBackgroundColor(0x01000000);
            int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(2, 2, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(v, lp);
            overlay = v;
        } catch (Throwable ignored) {}
    }

    private void removeOverlay() {
        try {
            if (overlay != null) {
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                wm.removeView(overlay);
            }
        } catch (Throwable ignored) {}
        overlay = null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "本地构建引擎", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("保持 MCP 服务和本地编译任务运行");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification notify(String title, String text) {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 1, i, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text == null ? "" : text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(pi)
                .setOngoing(true)
                .setColor(Color.rgb(255, 107, 53));
        return b.build();
    }
}
