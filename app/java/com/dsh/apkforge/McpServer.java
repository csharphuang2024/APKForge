package com.dsh.apkforge;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class McpServer {
    private static final String TAG = "APKForgeMcp";
    private static final String PROTOCOL = "2025-06-18";
    private static McpServer instance;

    private final Context context;
    private final BuildManager manager;
    private final Toolchain toolchain;
    private final SecureRandom rng = new SecureRandom();
    private ServerSocket server;
    private Thread acceptThread;
    private ExecutorService pool;
    private volatile int port = 8765;
    private volatile String token = "";
    private volatile boolean lan = false;
    private volatile boolean running = false;

    private McpServer(Context c) {
        this.context = c.getApplicationContext();
        this.manager = BuildManager.get(context);
        this.toolchain = manager.toolchain();
    }

    public static synchronized McpServer get(Context c) {
        if (instance == null) instance = new McpServer(c);
        return instance;
    }

    public synchronized void start() {
        if (running && server != null && !server.isClosed() && acceptThread != null && acceptThread.isAlive()) return;
        // A previous accept loop may have died silently; clean up and rebind.
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        running = false;
        JSONObject s = Store.settings(context);
        token = s.optString("token", "");
        lan = s.optBoolean("lan", false);
        int wanted = s.optInt("port", 8765);
        int bound = -1;
        for (int i = 0; i < 20; i++) {
            int p = wanted + i;
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(lan ? InetAddress.getByName("0.0.0.0") : InetAddress.getByName("127.0.0.1"), p), 50);
                server = ss;
                port = p;
                bound = p;
                break;
            } catch (Exception e) {
                Log.w(TAG, "bind " + p + " failed: " + e.getMessage());
            }
        }
        if (bound < 0) {
            Log.e(TAG, "MCP server could not bind any port");
            return;
        }
        if (bound != wanted) {
            try { Store.saveSettings(context, new JSONObject().put("port", bound)); } catch (Exception ignored) {}
        }
        pool = Executors.newCachedThreadPool();
        running = true;
        acceptThread = new Thread(this::acceptLoop, "mcp-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        startWatchdog();
        Log.i(TAG, "MCP listening on " + (lan ? "0.0.0.0" : "127.0.0.1") + ":" + port);
    }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        if (pool != null) { pool.shutdownNow(); pool = null; }
        acceptThread = null;
    }

    public synchronized void restart() {
        stop();
        start();
    }

    public boolean isRunning() { return running; }
    public int port() { return port; }
    public String token() { return token; }
    public boolean lan() { return lan; }

    public String url() {
        return "http://" + (lan ? "0.0.0.0" : "127.0.0.1") + ":" + port + "/mcp";
    }

    public String localUrl() {
        return "http://127.0.0.1:" + port + "/mcp";
    }

    private void acceptLoop() {
        while (running) {
            try {
                ServerSocket ss = server;
                if (ss == null) break;
                Socket socket = ss.accept();
                ExecutorService ex = pool;
                if (ex != null) ex.submit(() -> handle(socket));
                else socket.close();
            } catch (Throwable e) {
                if (running) Log.w(TAG, "accept: " + e);
                if (e instanceof Error) break;
            }
        }
    }

    private void startWatchdog() {
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(15000); } catch (InterruptedException e) { return; }
                if (!running) return;
                if (server == null || server.isClosed() || acceptThread == null || !acceptThread.isAlive()) {
                    Log.w(TAG, "MCP accept thread dead, restarting");
                    start();
                    return;
                }
            }
        }, "mcp-watchdog");
        t.setDaemon(true);
        t.start();
    }

    private static class Req {
        String method;
        String path;
        String query;
        Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
        String bodyText() { return new String(body, StandardCharsets.UTF_8); }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(30000);
            Req req = readRequest(socket);
            if (req == null) return;
            if ("OPTIONS".equals(req.method)) { send(socket, 204, "text/plain", new byte[0], null, null); return; }

            if ("/".equals(req.path)) {
                send(socket, 200, "text/plain; charset=utf-8", ("APKForge MCP\n" + localUrl() + "\n").getBytes(StandardCharsets.UTF_8), null, null);
                return;
            }
            if ("/health".equals(req.path)) {
                JSONObject h = status();
                h.remove("token");
                sendJson(socket, 200, h, null);
                return;
            }
            if (!authorized(req)) {
                sendJson(socket, 401, errorObj("unauthorized"), null);
                return;
            }
            if ("/api/status".equals(req.path)) {
                sendJson(socket, 200, status(), null);
                return;
            }
            if ("/api/projects".equals(req.path)) {
                sendJson(socket, 200, Store.projects(context), null);
                return;
            }
            if ("/api/builds".equals(req.path)) {
                JSONArray a = new JSONArray();
                for (BuildRecord b : manager.list(null, 50)) a.put(b.toJson());
                sendJson(socket, 200, a, null);
                return;
            }
            if ("/api/build".equals(req.path) && "POST".equals(req.method)) {
                JSONObject args = new JSONObject(req.bodyText());
                Project p = resolveProject(args.optString("project"));
                BuildRecord b = manager.start(p, args.optBoolean("clean", false), args.optBoolean("install", false), args.optString("engine", "auto"));
                sendJson(socket, 200, b.toJson(), null);
                return;
            }
            if ("/mcp".equals(req.path)) {
                if ("GET".equals(req.method)) { sse(socket); return; }
                if ("DELETE".equals(req.method)) { send(socket, 200, "text/plain", new byte[0], null, null); return; }
                if (!"POST".equals(req.method)) { sendJson(socket, 405, errorObj("method not allowed"), null); return; }
                String body = req.bodyText().trim();
                if (body.isEmpty()) { sendJson(socket, 400, errorObj("empty body"), null); return; }
                String session = req.headers.get("mcp-session-id");
                if (session == null || session.isEmpty()) session = newSession();
                if (body.startsWith("[")) {
                    JSONArray in = new JSONArray(body);
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < in.length(); i++) {
                        JSONObject r = rpc(in.optJSONObject(i), session);
                        if (r != null) out.put(r);
                    }
                    if (out.length() == 0) send(socket, 202, "text/plain", new byte[0], null, null);
                    else sendJson(socket, 200, out, session);
                } else {
                    JSONObject in = new JSONObject(body);
                    JSONObject out = rpc(in, session);
                    if (out == null) send(socket, 202, "text/plain", new byte[0], null, null);
                    else sendJson(socket, 200, out, session);
                }
                return;
            }
            sendJson(socket, 404, errorObj("not found"), null);
        } catch (Throwable t) {
            Log.w(TAG, "handle error", t);
            try { sendJson(socket, 500, errorObj(String.valueOf(t.getMessage())), null); } catch (Throwable ignored) {}
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private boolean authorized(Req req) {
        if (token == null || token.isEmpty()) return true;
        String got = null;
        String h = req.headers.get("authorization");
        if (h != null && h.toLowerCase(Locale.US).startsWith("bearer ")) got = h.substring(7).trim();
        if (got == null) got = queryParam(req.query, "token");
        if (got == null) return false;
        return constantTimeEquals(got, token);
    }

    private static boolean constantTimeEquals(String a, String b) {
        try {
            return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { return false; }
    }

    private String newSession() {
        byte[] b = new byte[16];
        rng.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private JSONObject rpc(JSONObject req, String session) {
        if (req == null) return null;
        Object id = req.opt("id");
        String method = req.optString("method", "");
        if (id == null && method.startsWith("notifications/")) return null;
        try {
            JSONObject result;
            switch (method) {
                case "initialize":
                    result = new JSONObject();
                    String pv = PROTOCOL;
                    try {
                        String asked = req.optJSONObject("params") == null ? "" : req.optJSONObject("params").optString("protocolVersion", "");
                        if ("2024-11-05".equals(asked) || "2025-03-26".equals(asked) || "2025-06-18".equals(asked)) pv = asked;
                    } catch (Exception ignored) {}
                    result.put("protocolVersion", pv);
                    JSONObject caps = new JSONObject();
                    caps.put("tools", new JSONObject().put("listChanged", false));
                    caps.put("resources", new JSONObject());
                    result.put("capabilities", caps);
                    JSONObject info = new JSONObject();
                    info.put("name", "apkforge");
                    info.put("version", "1.1.0");
                    result.put("serverInfo", info);
                    result.put("instructions", "本机 Android 编译打包服务。先调用 buildbox_info / list_projects，再用 build_project 构建；get_build_log 查看日志；read_project_file / write_project_file 可直接改代码。");
                    return ok(id, result);
                case "ping":
                    return ok(id, new JSONObject());
                case "tools/list":
                    result = new JSONObject();
                    result.put("tools", toolList());
                    return ok(id, result);
                case "tools/call": {
                    try {
                        return ok(id, callTool(req.optJSONObject("params")));
                    } catch (Throwable te) {
                        JSONObject r = new JSONObject();
                        JSONArray c = new JSONArray();
                        c.put(new JSONObject().put("type", "text").put("text", "工具执行失败: " + te.getMessage()));
                        r.put("content", c);
                        r.put("isError", true);
                        return ok(id, r);
                    }
                }
                case "resources/list":
                    result = new JSONObject();
                    result.put("resources", new JSONArray());
                    return ok(id, result);
                case "prompts/list":
                    result = new JSONObject();
                    result.put("prompts", new JSONArray());
                    return ok(id, result);
                case "notifications/initialized":
                    return null;
                default:
                    return err(id, -32601, "Method not found: " + method);
            }
        } catch (Throwable t) {
            Log.w(TAG, "rpc error", t);
            return err(id, -32603, String.valueOf(t.getMessage()));
        }
    }

    private JSONObject ok(Object id, Object result) {
        JSONObject o = new JSONObject();
        try { o.put("jsonrpc", "2.0"); o.put("id", id == null ? JSONObject.NULL : id); o.put("result", result); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject err(Object id, int code, String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("jsonrpc", "2.0"); o.put("id", id == null ? JSONObject.NULL : id);
            o.put("error", new JSONObject().put("code", code).put("message", msg));
        } catch (Exception ignored) {}
        return o;
    }

    private JSONObject errorObj(String msg) {
        JSONObject o = new JSONObject();
        try { o.put("ok", false); o.put("error", msg); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject callTool(JSONObject params) throws Exception {
        JSONObject args = params == null ? new JSONObject() : params.optJSONObject("arguments");
        if (args == null) args = new JSONObject();
        String name = params == null ? "" : params.optString("name");
        JSONObject structured = new JSONObject();
        String text;
        switch (name) {
            case "buildbox_info": {
                structured = status();
                text = "APKForge 1.1.0 · " + (toolchain.isReady() ? "工具链就绪" : "工具链未就绪") + "\n"
                        + "MCP: " + localUrl() + "\n"
                        + "项目 " + Store.projects(context).length() + " 个，构建 " + Store.builds(context).length() + " 次。";
                break;
            }
            case "list_projects": {
                JSONArray a = Store.projects(context);
                structured.put("projects", a);
                text = "共 " + a.length() + " 个项目";
                for (int i = 0; i < a.length(); i++) {
                    JSONObject p = a.optJSONObject(i);
                    if (p != null) text += "\n- " + p.optString("name") + " [" + p.optString("id") + "] " + p.optString("appId") + " · " + p.optString("path");
                }
                break;
            }
            case "add_project": {
                Project p;
                String path = args.optString("path", "");
                String url = args.optString("url", "");
                if (!path.isEmpty()) p = ProjectImporter.importLocal(context, path, args.optString("name", ""));
                else if (!url.isEmpty()) p = ProjectImporter.importUrl(context, url, args.optString("name", ""));
                else throw new Exception("需要 path 或 url");
                structured = p.toJson();
                text = "已添加项目 " + p.name + " (" + p.id + ")\n" + p.path;
                break;
            }
            case "remove_project": {
                String ref = args.optString("project");
                Project p = resolveProject(ref);
                Store.removeProject(context, p.id);
                structured.put("removed", p.id);
                text = "已移除项目 " + p.name;
                break;
            }
            case "build_project":
            case "start_build": {
                Project p = resolveProject(args.optString("project"));
                boolean wait = !"start_build".equals(name) && args.optBoolean("wait", true);
                BuildRecord b = manager.start(p, args.optBoolean("clean", false), args.optBoolean("install", false));
                if (wait) b = manager.await(b.id, Math.max(1, args.optInt("timeout_sec", 600)) * 1000L);
                structured = b.toJson();
                text = buildText(b);
                break;
            }
            case "get_build": {
                BuildRecord b = manager.get(args.optString("build_id"));
                if (b == null) throw new Exception("构建不存在");
                structured = b.toJson();
                text = buildText(b);
                break;
            }
            case "wait_build": {
                BuildRecord b = manager.await(args.optString("build_id"), Math.max(1, args.optInt("timeout_sec", 600)) * 1000L);
                if (b == null) throw new Exception("构建不存在");
                structured = b.toJson();
                text = buildText(b);
                break;
            }
            case "list_builds": {
                List<BuildRecord> list = manager.list(args.optString("project", ""), Math.max(1, Math.min(100, args.optInt("limit", 20))));
                JSONArray a = new JSONArray();
                for (BuildRecord b : list) a.put(b.toJson());
                structured.put("builds", a);
                text = "共 " + a.length() + " 条构建记录";
                for (BuildRecord b : list) text += "\n- " + b.id + " " + b.status + " " + b.projectName + " " + b.step;
                break;
            }
            case "get_build_log": {
                BuildRecord b = manager.get(args.optString("build_id"));
                if (b == null) throw new Exception("构建不存在");
                String log = ZipUtil.tail(new File(b.logPath), Math.max(10, Math.min(2000, args.optInt("tail_lines", 200))));
                structured.put("build", b.toJson());
                structured.put("log", log);
                text = log;
                break;
            }
            case "install_build": {
                BuildRecord b = manager.get(args.optString("build_id"));
                if (b == null || b.apkPath == null || b.apkPath.isEmpty()) throw new Exception("没有可安装的 APK");
                String st = Installer.install(context, new File(b.apkPath), b.id);
                b.installStatus = st;
                Store.updateBuild(context, b);
                structured = b.toJson();
                text = "安装流程: " + st + (st.contains("installer") ? "\n请在系统弹窗中确认安装。" : "");
                break;
            }
            case "cancel_build": {
                String id = args.optString("build_id");
                boolean ok = manager.cancel(id);
                structured.put("cancelled", ok).put("build_id", id);
                text = ok ? "已请求取消 " + id : "构建不存在或已结束";
                break;
            }
            case "import_toolchain": {
                File z = args.optString("zip_path", "").isEmpty() ? ToolchainInstaller.defaultZip(context) : new File(args.optString("zip_path"));
                ToolchainInstaller.importZip(context, z);
                structured = ToolchainInstaller.status(context);
                text = "已开始导入工具链: " + z + "\n可调用 toolchain_status 查看进度。";
                break;
            }
            case "toolchain_status": {
                structured = toolchain.status();
                structured.put("installer", ToolchainInstaller.status(context));
                text = (toolchain.isReady() ? "工具链就绪" : "工具链未就绪") + "\n" + toolchain.root() + "\n" + toolchain.status().toString(2);
                break;
            }
            case "list_project_files": {
                Project p = resolveProject(args.optString("project"));
                JSONArray files = listProjectFiles(new File(p.path), args.optString("glob", ""), Math.max(1, Math.min(2000, args.optInt("max", 500))));
                structured.put("project", p.id).put("files", files);
                text = "文件 " + files.length() + " 个";
                for (int i = 0; i < Math.min(files.length(), 80); i++) text += "\n" + files.optString(i);
                break;
            }
            case "read_project_file": {
                Project p = resolveProject(args.optString("project"));
                File f = safeProjectFile(p, args.optString("path"));
                if (!f.isFile()) throw new Exception("文件不存在: " + args.optString("path"));
                if (f.length() > 2 * 1024 * 1024) throw new Exception("文件过大");
                String content = ProjectDetector.read(f);
                structured.put("path", args.optString("path")).put("content", content).put("bytes", f.length());
                text = content;
                break;
            }
            case "write_project_file": {
                Project p = resolveProject(args.optString("project"));
                File f = safeProjectFile(p, args.optString("path"));
                String content = args.optString("content", "");
                File parent = f.getParentFile();
                if (parent != null) parent.mkdirs();
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                }
                structured.put("path", args.optString("path")).put("bytes", content.getBytes(StandardCharsets.UTF_8).length);
                text = "已写入 " + args.optString("path") + " (" + content.length() + " chars)";
                break;
            }
            case "mcp_config": {
                structured.put("config", clientConfig());
                text = clientConfig();
                break;
            }
            default:
                throw new Exception("未知工具: " + name);
        }
        JSONObject res = new JSONObject();
        JSONArray content = new JSONArray();
        content.put(new JSONObject().put("type", "text").put("text", text));
        res.put("content", content);
        res.put("structuredContent", structured);
        res.put("isError", false);
        return res;
    }

    private String buildText(BuildRecord b) {
        String s = "构建 " + b.id + " · " + b.status + " · " + b.step + " (" + b.progress + "%)\n项目: " + b.projectName;
        if (b.apkPath != null && !b.apkPath.isEmpty()) s += "\nAPK: " + b.apkPath + "\n大小: " + b.apkSize + " bytes";
        if (b.error != null && !b.error.isEmpty()) s += "\n错误: " + b.error;
        if (b.installStatus != null && !b.installStatus.isEmpty()) s += "\n安装: " + b.installStatus;
        return s;
    }

    private Project resolveProject(String ref) throws Exception {
        if (ref == null || ref.trim().isEmpty()) throw new Exception("缺少 project 参数（项目 id / 名称 / 路径）");
        ref = ref.trim();
        Project byId = Store.project(context, ref);
        if (byId != null) return byId;
        JSONArray a = Store.projects(context);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (ref.equals(o.optString("name")) || ref.equals(o.optString("path"))) return Project.from(o);
        }
        File f = new File(ref);
        if (f.isDirectory()) return ProjectImporter.importLocal(context, ref, f.getName());
        throw new Exception("项目不存在: " + ref);
    }

    private File safeProjectFile(Project p, String rel) throws Exception {
        File root = new File(p.path).getCanonicalFile();
        File f = new File(root, rel == null ? "" : rel).getCanonicalFile();
        String rp = root.getPath() + File.separator;
        if (!f.getPath().equals(root.getPath()) && !f.getPath().startsWith(rp)) throw new Exception("路径越界");
        return f;
    }

    private JSONArray listProjectFiles(File root, String glob, int max) {
        JSONArray out = new JSONArray();
        walkFiles(root, root, glob, max, out);
        return out;
    }

    private void walkFiles(File root, File dir, String glob, int max, JSONArray out) {
        if (out.length() >= max || dir == null || !dir.isDirectory()) return;
        String n = dir.getName();
        if (n.equals(".git") || n.equals("build") || n.equals(".gradle") || n.equals("node_modules")) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        java.util.Arrays.sort(list, ComparatorCompat.byName());
        for (File f : list) {
            if (out.length() >= max) return;
            if (f.isDirectory()) walkFiles(root, f, glob, max, out);
            else {
                String rel = root.toURI().relativize(f.toURI()).getPath();
                if (glob == null || glob.isEmpty() || rel.matches(glob) || f.getName().matches(glob)) out.put(rel);
            }
        }
    }

    private static class ComparatorCompat {
        static java.util.Comparator<File> byName() {
            return (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        }
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "APKForge");
            o.put("version", "1.1.0");
            o.put("running", running);
            o.put("url", localUrl());
            o.put("lan", lan);
            o.put("port", port);
            o.put("token", token);
            o.put("toolchain", toolchain.status());
            o.put("builds", manager.status());
            o.put("installer", ToolchainInstaller.status(context));
            o.put("time", System.currentTimeMillis());
        } catch (Exception ignored) {}
        return o;
    }

    public String clientConfig() {
        JSONObject cfg = new JSONObject();
        try {
            JSONObject headers = new JSONObject().put("Authorization", "Bearer " + token);
            JSONObject server = new JSONObject()
                    .put("type", "http")
                    .put("url", localUrl())
                    .put("headers", headers);
            cfg.put("mcpServers", new JSONObject().put("apkforge", server));
        } catch (Exception ignored) {}
        try { return cfg.toString(2); } catch (Exception e) { return "{}"; }
    }

    private JSONArray toolList() {
        JSONArray a = new JSONArray();
        a.put(tool("buildbox_info", "查看 APKForge 状态、MCP 地址、工具链和项目统计。", props(), null));
        a.put(tool("list_projects", "列出已登记项目。", props(), null));
        a.put(tool("add_project", "添加本地项目路径或远程 ZIP 项目（支持 GitHub URL）。", props(
                p("path", "string", "本地项目绝对路径，如 /sdcard/Download/MyApp"),
                p("url", "string", "远程 ZIP 地址或 GitHub 仓库地址"),
                p("name", "string", "可选项目名")), null));
        a.put(tool("remove_project", "移除项目登记（不删除磁盘文件）。", props(
                p("project", "string", "项目 id / 名称 / 路径")), req("project")));
        a.put(tool("build_project", "编译并打包 APK，默认等待构建结束。支持 Kotlin/Java、资源、assets、本地 jar/aar。", props(
                p("project", "string", "项目 id / 名称 / 路径"),
                p("clean", "boolean", "是否清理构建目录"),
                p("install", "boolean", "构建成功后是否拉起系统安装器"),
                p("wait", "boolean", "是否等待完成，默认 true"),
                p("engine", "string", "auto | gradle | lite，默认 auto"),
                p("timeout_sec", "number", "等待超时秒数，默认 600")), req("project")));
        a.put(tool("start_build", "异步启动构建，立即返回 build_id。", props(
                p("project", "string", "项目 id / 名称 / 路径"),
                p("clean", "boolean", "是否清理"),
                p("install", "boolean", "是否安装"),
                p("engine", "string", "auto | gradle | lite")), req("project")));
        a.put(tool("get_build", "查询构建状态和产物路径。", props(
                p("build_id", "string", "构建 id")), req("build_id")));
        a.put(tool("wait_build", "等待构建结束。", props(
                p("build_id", "string", "构建 id"),
                p("timeout_sec", "number", "超时秒数，默认 600")), req("build_id")));
        a.put(tool("list_builds", "列出最近构建。", props(
                p("project", "string", "可选项目过滤"),
                p("limit", "number", "条数，默认 20")), null));
        a.put(tool("get_build_log", "读取构建日志尾部。", props(
                p("build_id", "string", "构建 id"),
                p("tail_lines", "number", "行数，默认 200")), req("build_id")));
        a.put(tool("install_build", "拉起系统安装器安装构建产物。", props(
                p("build_id", "string", "构建 id")), req("build_id")));
        a.put(tool("cancel_build", "取消正在进行的构建。", props(
                p("build_id", "string", "构建 id")), req("build_id")));
        a.put(tool("toolchain_status", "查看本地 JDK/aapt2/Kotlin 工具链状态。", props(), null));
        a.put(tool("import_toolchain", "导入本地工具链 ZIP（默认 /sdcard/Download/APKForge/toolchain.zip）。", props(
                p("zip_path", "string", "可选 ZIP 绝对路径")), null));
        a.put(tool("list_project_files", "列出项目文件（便于定位源码）。", props(
                p("project", "string", "项目 id / 名称 / 路径"),
                p("glob", "string", "可选文件名 glob，如 *.kt"),
                p("max", "number", "最大数量，默认 500")), req("project")));
        a.put(tool("read_project_file", "读取项目内文件。", props(
                p("project", "string", "项目"),
                p("path", "string", "相对项目根路径")), req("project", "path")));
        a.put(tool("write_project_file", "写入/新建项目内文件，可直接改代码后重新 build。", props(
                p("project", "string", "项目"),
                p("path", "string", "相对项目根路径"),
                p("content", "string", "完整文件内容")), req("project", "path", "content")));
        a.put(tool("mcp_config", "生成 MCP 客户端 JSON 配置。", props(), null));
        return a;
    }

    private JSONObject tool(String name, String desc, JSONObject props, JSONArray required) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("description", desc);
            JSONObject schema = new JSONObject();
            schema.put("type", "object");
            schema.put("properties", props);
            if (required != null) schema.put("required", required);
            o.put("inputSchema", schema);
        } catch (Exception ignored) {}
        return o;
    }

    private JSONObject p(String name, String type, String desc) {
        JSONObject o = new JSONObject();
        try { o.put("type", type); o.put("description", desc); o.put("__name", name); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject props(Object... items) {
        JSONObject o = new JSONObject();
        for (Object item : items) {
            if (!(item instanceof JSONObject)) continue;
            JSONObject schema = (JSONObject) item;
            String name = schema.optString("__name");
            schema.remove("__name");
            if (!name.isEmpty()) {
                try { o.put(name, schema); } catch (Exception ignored) {}
            }
        }
        return o;
    }

    private JSONArray req(String... names) {
        JSONArray a = new JSONArray();
        for (String n : names) a.put(n);
        return a;
    }

    private void sse(Socket socket) throws Exception {
        socket.setSoTimeout(0);
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/event-stream\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: keep-alive\r\n"
                + "Access-Control-Allow-Origin: *\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(": apkforge mcp stream\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        for (int i = 0; i < 120; i++) {
            Thread.sleep(15000);
            out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private void sendJson(Socket socket, int code, Object obj, String session) throws Exception {
        String s = obj instanceof JSONArray ? ((JSONArray) obj).toString() : ((JSONObject) obj).toString();
        Map<String, String> extra = new HashMap<>();
        if (session != null) extra.put("Mcp-Session-Id", session);
        send(socket, code, "application/json; charset=utf-8", s.getBytes(StandardCharsets.UTF_8), extra, null);
    }

    private void send(Socket socket, int code, String type, byte[] body, Map<String, String> extra, String connection) throws Exception {
        OutputStream out = socket.getOutputStream();
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(code == 200 ? "OK" : code == 204 ? "No Content" : code == 202 ? "Accepted" : code == 400 ? "Bad Request" : code == 401 ? "Unauthorized" : code == 404 ? "Not Found" : code == 405 ? "Method Not Allowed" : "Error").append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Connection: ").append(connection == null ? "close" : connection).append("\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        h.append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n");
        h.append("Access-Control-Allow-Headers: Authorization, Content-Type, Mcp-Session-Id, Accept\r\n");
        h.append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n");
        if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private Req readRequest(Socket socket) throws Exception {
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) return null;
            head.write(b);
            if (head.size() > 64 * 1024) throw new Exception("HTTP header too large");
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = 0;
        }
        String raw = new String(head.toByteArray(), StandardCharsets.UTF_8);
        String[] lines = raw.split("\r\n");
        if (lines.length == 0) return null;
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        Req r = new Req();
        r.method = first[0];
        String target = first[1];
        int qi = target.indexOf('?');
        if (qi >= 0) { r.path = target.substring(0, qi); r.query = target.substring(qi + 1); }
        else { r.path = target; r.query = ""; }
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c <= 0) continue;
            r.headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.US), lines[i].substring(c + 1).trim());
        }
        String expect = r.headers.get("expect");
        if (expect != null && expect.toLowerCase(Locale.US).contains("100-continue")) {
            OutputStream o = socket.getOutputStream();
            o.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            o.flush();
        }
        int len = 0;
        try { len = Integer.parseInt(r.headers.getOrDefault("content-length", "0")); } catch (Exception ignored) {}
        if (len > 8 * 1024 * 1024) throw new Exception("body too large");
        if (len > 0) {
            byte[] b = new byte[len];
            int read = 0;
            while (read < len) {
                int n = in.read(b, read, len - read);
                if (n < 0) break;
                read += n;
            }
            r.body = b;
        }
        return r;
    }

    private static String queryParam(String q, String key) {
        if (q == null || q.isEmpty()) return null;
        for (String part : q.split("&")) {
            int i = part.indexOf('=');
            String k = i < 0 ? part : part.substring(0, i);
            if (!k.equals(key)) continue;
            String v = i < 0 ? "" : part.substring(i + 1);
            try { return URLDecoder.decode(v, "UTF-8"); } catch (Exception e) { return v; }
        }
        return null;
    }
}
