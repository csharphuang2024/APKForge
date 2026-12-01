package com.dsh.apkforge;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

public class NativeBridge {
    private final Activity activity;
    private final WebView web;
    private final BuildManager manager;
    private final Toolchain toolchain;
    private final McpServer server;

    public NativeBridge(Activity a, WebView w) {
        this.activity = a;
        this.web = w;
        this.manager = BuildManager.get(a);
        this.toolchain = manager.toolchain();
        this.server = McpServer.get(a);
    }

    @JavascriptInterface
    public String api(String method, String argsJson) {
        JSONObject args = new JSONObject();
        try { if (argsJson != null && !argsJson.isEmpty()) args = new JSONObject(argsJson); } catch (Exception ignored) {}
        try {
            Object data;
            switch (method) {
                case "status": data = status(); break;
                case "projects": data = Store.projects(activity); break;
                case "builds": data = buildList(args); break;
                case "addProject": data = addProject(args); break;
                case "removeProject": data = removeProject(args); break;
                case "build": data = build(args); break;
                case "getBuild": data = getBuild(args); break;
                case "getLog": data = getLog(args); break;
                case "cancelBuild": data = manager.cancel(args.optString("build_id")); break;
                case "installBuild": data = installBuild(args); break;
                case "saveSettings": data = saveSettings(args); break;
                case "restartServer": server.restart(); data = server.status(); break;
                case "toolchainStatus": data = toolchainStatus(); break;
                case "importToolchain": data = importToolchain(args); break;
                case "pickProject": activity.runOnUiThread(((MainActivity) activity)::pickProjectPath); data = true; break;
                case "pickZip": activity.runOnUiThread(((MainActivity) activity)::pickZip); data = true; break;
                case "openUrl": openUrl(args.optString("url")); data = true; break;
                case "openInstallSettings": openInstallSettings(); data = true; break;
                case "openBatterySettings": openBatterySettings(); data = true; break;
                case "openOverlaySettings": openOverlaySettings(); data = true; break;
                case "mcpConfig": data = server.clientConfig(); break;
                case "deleteBuild": data = deleteBuild(args); break;
                default: throw new Exception("未知方法: " + method);
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("data", data == null ? JSONObject.NULL : data);
            return out.toString();
        } catch (Throwable t) {
            JSONObject out = new JSONObject();
            try { out.put("ok", false); out.put("error", String.valueOf(t.getMessage())); } catch (Exception ignored) {}
            return out.toString();
        }
    }

    private JSONObject status() throws Exception {
        JSONObject o = new JSONObject();
        o.put("app", "APKForge");
        o.put("version", "1.1.0");
        o.put("mcp", server.status());
        o.put("toolchain", toolchain.status());
        o.put("installer", ToolchainInstaller.status(activity));
        o.put("counts", manager.status());
        o.put("device", Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("projects", Store.projects(activity));
        o.put("builds", buildList(new JSONObject()));
        return o;
    }

    private JSONArray buildList(JSONObject args) throws Exception {
        JSONArray a = new JSONArray();
        for (BuildRecord b : manager.list(args.optString("project", ""), Math.max(1, Math.min(100, args.optInt("limit", 40))))) a.put(b.toJson());
        return a;
    }

    private Object addProject(JSONObject args) throws Exception {
        String path = args.optString("path", "").trim();
        String url = args.optString("url", "").trim();
        String name = args.optString("name", "").trim();
        if (!path.isEmpty()) return ProjectImporter.importLocal(activity, path, name).toJson();
        if (!url.isEmpty()) {
            new Thread(() -> {
                try {
                    Project p = ProjectImporter.importUrl(activity, url, name);
                    ((MainActivity) activity).js("window.onAsync(" + JSONObject.quote("项目已添加: " + p.name) + ",'projects')");
                } catch (Throwable t) {
                    ((MainActivity) activity).js("window.onAsyncError(" + JSONObject.quote(String.valueOf(t.getMessage())) + ")");
                }
            }, "import-url").start();
            JSONObject o = new JSONObject();
            o.put("queued", true);
            return o;
        }
        throw new Exception("需要本地路径或远程 ZIP 地址");
    }

    private Object removeProject(JSONObject args) throws Exception {
        String id = args.optString("project");
        Store.removeProject(activity, id);
        return true;
    }

    private Object build(JSONObject args) throws Exception {
        if (!toolchain.isReady()) throw new Exception("工具链未就绪，请先导入 toolchain.zip");
        String id = args.optString("project");
        Project p = Store.project(activity, id);
        if (p == null) throw new Exception("项目不存在");
        BuildRecord b = manager.start(p, args.optBoolean("clean", false), args.optBoolean("install", false), args.optString("engine", "auto"));
        return b.toJson();
    }

    private Object getBuild(JSONObject args) throws Exception {
        BuildRecord b = manager.get(args.optString("build_id"));
        if (b == null) throw new Exception("构建不存在");
        JSONObject o = b.toJson();
        o.put("log_tail", ZipUtil.tail(new File(b.logPath), 300));
        return o;
    }

    private Object getLog(JSONObject args) throws Exception {
        BuildRecord b = manager.get(args.optString("build_id"));
        if (b == null) throw new Exception("构建不存在");
        JSONObject o = new JSONObject();
        o.put("build", b.toJson());
        o.put("log", ZipUtil.tail(new File(b.logPath), Math.max(20, Math.min(1000, args.optInt("tail", 400)))));
        return o;
    }

    private Object installBuild(JSONObject args) throws Exception {
        BuildRecord b = manager.get(args.optString("build_id"));
        if (b == null || b.apkPath == null || b.apkPath.isEmpty()) throw new Exception("没有可安装的 APK");
        String st = Installer.install(activity, new File(b.apkPath), b.id);
        b.installStatus = st;
        Store.updateBuild(activity, b);
        return b.toJson();
    }

    private Object saveSettings(JSONObject args) throws Exception {
        JSONObject patch = new JSONObject();
        if (args.has("port")) patch.put("port", Math.max(1024, Math.min(65535, args.optInt("port", 8765))));
        if (args.has("token")) patch.put("token", args.optString("token", "").trim());
        if (args.has("lan")) patch.put("lan", args.optBoolean("lan", false));
        Store.saveSettings(activity, patch);
        server.restart();
        return server.status();
    }

    private Object toolchainStatus() throws Exception {
        JSONObject o = toolchain.status();
        o.put("installer", ToolchainInstaller.status(activity));
        return o;
    }

    private Object importToolchain(JSONObject args) throws Exception {
        File zip = args.optString("path", "").isEmpty() ? ToolchainInstaller.defaultZip(activity) : new File(args.optString("path"));
        ToolchainInstaller.importZip(activity, zip);
        return ToolchainInstaller.status(activity);
    }

    private Object deleteBuild(JSONObject args) throws Exception {
        BuildRecord b = manager.get(args.optString("build_id"));
        if (b != null) {
            if (b.apkPath != null && !b.apkPath.isEmpty()) new File(b.apkPath).delete();
            if (b.logPath != null && !b.logPath.isEmpty()) new File(b.logPath).delete();
        }
        return true;
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void openOverlaySettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + activity.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void openBatterySettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + activity.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + activity.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(i);
            } catch (Throwable ignored) {}
        }
    }

    private void openInstallSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Throwable ignored) {}
    }
}
