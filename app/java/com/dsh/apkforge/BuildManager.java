package com.dsh.apkforge;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class BuildManager {
    public interface Listener { void onBuild(BuildRecord b); }

    private static BuildManager instance;
    private final Context context;
    private final Toolchain toolchain;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<String, BuildRecord> records = new ConcurrentHashMap<>();
    private final Map<String, Builder> builders = new ConcurrentHashMap<>();
    private final Map<String, AtomicBoolean> cancels = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private BuildManager(Context c) {
        this.context = c.getApplicationContext();
        this.toolchain = new Toolchain(context);
        markInterrupted();
    }

    public static synchronized BuildManager get(Context c) {
        if (instance == null) instance = new BuildManager(c);
        return instance;
    }

    public Toolchain toolchain() { return toolchain; }

    private void markInterrupted() {
        JSONArray a = Store.builds(context);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String st = o.optString("status");
            if ("running".equals(st) || "queued".equals(st)) {
                BuildRecord b = BuildRecord.from(o);
                b.status = "failed";
                b.step = "进程中断";
                b.error = "应用进程在构建过程中被系统结束";
                b.finishedAt = System.currentTimeMillis();
                Store.updateBuild(context, b);
            }
        }
    }

    public void addListener(Listener l) { if (l != null) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public BuildRecord start(Project project, boolean clean, boolean install) {
        return start(project, clean, install, "auto");
    }

    public BuildRecord start(Project project, boolean clean, boolean install, String engine) {
        BuildRecord b = new BuildRecord();
        b.id = Store.newId("b");
        b.projectId = project.id;
        b.projectName = project.name;
        b.appId = project.appId;
        b.variant = "debug";
        b.engine = engine == null ? "auto" : engine;
        b.status = "queued";
        b.step = "排队中";
        b.startedAt = System.currentTimeMillis();
        b.logPath = new File(App.dir("builds"), b.id + ".log").getAbsolutePath();
        b.installStatus = install ? "pending" : "";
        records.put(b.id, b);
        cancels.put(b.id, new AtomicBoolean(false));
        Store.addBuild(context, b);
        notify(b);
        Builder builder = new Builder(context, toolchain, project, b, this, clean, install, cancels.get(b.id));
        builders.put(b.id, builder);
        executor.submit(builder);
        return b;
    }

    void update(BuildRecord b) {
        records.put(b.id, b);
        Store.updateBuild(context, b);
        notify(b);
    }

    void finish(BuildRecord b) {
        b.finishedAt = System.currentTimeMillis();
        b.progress = 100;
        if (b.isDone()) {
            // keep status
        } else {
            b.status = "failed";
        }
        records.put(b.id, b);
        Store.updateBuild(context, b);
        builders.remove(b.id);
        if (b.projectId != null) {
            Project p = Store.project(context, b.projectId);
            if (p != null) {
                p.lastStatus = b.status;
                p.lastBuildAt = System.currentTimeMillis();
                if (b.appId != null && !b.appId.isEmpty()) p.appId = b.appId;
                Store.updateProject(context, p);
            }
        }
        notify(b);
        synchronized (b) { b.notifyAll(); }
    }

    public BuildRecord get(String id) {
        BuildRecord b = records.get(id);
        if (b != null) return b;
        return Store.build(context, id);
    }

    public List<BuildRecord> list(String projectId, int limit) {
        List<BuildRecord> out = new ArrayList<>();
        JSONArray a = Store.builds(context);
        for (int i = 0; i < a.length() && out.size() < limit; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            BuildRecord b = BuildRecord.from(o);
            BuildRecord live = records.get(b.id);
            if (live != null) b = live;
            if (projectId != null && !projectId.isEmpty() && !projectId.equals(b.projectId)) continue;
            out.add(b);
        }
        return out;
    }

    public BuildRecord await(String id, long timeoutMs) {
        BuildRecord b = get(id);
        if (b == null) return null;
        long deadline = System.currentTimeMillis() + Math.max(1000, timeoutMs);
        synchronized (b) {
            while (!b.isDone()) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { b.wait(Math.min(left, 1000)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        return b;
    }

    public boolean cancel(String id) {
        BuildRecord b = records.get(id);
        AtomicBoolean flag = cancels.get(id);
        if (b == null || b.isDone()) return false;
        b.status = "cancelled";
        b.step = "已取消";
        if (flag != null) flag.set(true);
        Builder builder = builders.get(id);
        if (builder != null) builder.cancel();
        update(b);
        synchronized (b) { b.notifyAll(); }
        return true;
    }

    private void notify(BuildRecord b) {
        for (Listener l : listeners) {
            try { l.onBuild(b); } catch (Throwable ignored) {}
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            JSONArray a = Store.builds(context);
            int ok = 0, fail = 0, running = 0;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                String s = x.optString("status");
                if ("success".equals(s)) ok++;
                else if ("failed".equals(s)) fail++;
                else if ("running".equals(s) || "queued".equals(s)) running++;
            }
            o.put("total", a.length());
            o.put("success", ok);
            o.put("failed", fail);
            o.put("running", running);
            o.put("projects", Store.projects(context).length());
            o.put("toolchain", toolchain.status());
        } catch (Exception ignored) {}
        return o;
    }
}
