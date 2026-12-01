package com.dsh.apkforge;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ProjectImporter {
    private static final String TAG = "APKForge";

    public static Project importLocal(Context c, String path, String name) throws Exception {
        File f = new File(path).getCanonicalFile();
        if (!f.isDirectory()) throw new Exception("目录不存在: " + path);
        ProjectSpec spec = ProjectDetector.detect(f);
        Project p = new Project();
        p.id = Store.newId("p");
        p.name = (name == null || name.trim().isEmpty()) ? spec.name : name.trim();
        p.path = f.getAbsolutePath();
        p.source = "local";
        p.appId = spec.applicationId;
        p.addedAt = System.currentTimeMillis();
        p.lastStatus = "none";
        Store.addProject(c, p);
        return p;
    }

    public static Project importZip(Context c, File zip, String name) throws Exception {
        String slug = slug(name == null || name.isEmpty() ? zip.getName().replace(".zip", "") : name);
        File dest = new File(App.dir("projects"), slug + "-" + Long.toString(System.currentTimeMillis(), 36));
        if (!dest.mkdirs()) throw new Exception("无法创建项目目录");
        ZipUtil.unzip(zip, dest);
        File root = dest;
        File[] list = dest.listFiles();
        if (list != null && list.length == 1 && list[0].isDirectory()) root = list[0];
        File manifest = findManifest(root, 0);
        if (manifest == null) throw new Exception("压缩包中未找到 AndroidManifest.xml");
        ProjectSpec spec = ProjectDetector.detect(root);
        Project p = new Project();
        p.id = Store.newId("p");
        p.name = (name == null || name.trim().isEmpty()) ? spec.name : name.trim();
        p.path = root.getAbsolutePath();
        p.source = "remote";
        p.appId = spec.applicationId;
        p.addedAt = System.currentTimeMillis();
        p.lastStatus = "none";
        Store.addProject(c, p);
        return p;
    }

    public static Project importUrl(Context c, String rawUrl, String name) throws Exception {
        if (rawUrl == null || !rawUrl.startsWith("http")) throw new Exception("仅支持 http(s) 项目 ZIP 地址");
        String url = normalize(rawUrl);
        File tmp = new File(c.getCacheDir(), "project-" + System.currentTimeMillis() + ".zip");
        try {
            download(url, tmp);
            return importZip(c, tmp, name);
        } finally {
            tmp.delete();
        }
    }

    private static String normalize(String url) {
        Matcher m = Pattern.compile("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/#?]+)(?:/tree/([^/?#]+))?.*$").matcher(url);
        if (m.find()) {
            String u = m.group(1);
            String r = m.group(2).replaceAll("\\.git$", "");
            String b = m.group(3);
            if (b == null || b.isEmpty()) b = "main";
            return "https://codeload.github.com/" + u + "/" + r + "/zip/refs/heads/" + b;
        }
        return url;
    }

    private static void download(String url, File dest) throws Exception {
        Exception last = null;
        for (int i = 0; i < 2; i++) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("User-Agent", "APKForge/1.0 (Android)");
                conn.setRequestProperty("Accept", "application/zip,application/octet-stream,*/*");
                int code = conn.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code + " " + url);
                long total = conn.getContentLengthLong();
                if (total > 300L * 1024 * 1024) throw new Exception("压缩包过大");
                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                return;
            } catch (Exception e) {
                last = e;
                if (url.contains("/refs/heads/main")) url = url.replace("/refs/heads/main", "/refs/heads/master");
                else break;
            }
        }
        throw last == null ? new Exception("下载失败") : last;
    }

    private static File findManifest(File dir, int depth) {
        if (dir == null || depth > 3) return null;
        if (new File(dir, "AndroidManifest.xml").isFile()) return new File(dir, "AndroidManifest.xml");
        if (new File(dir, "src/main/AndroidManifest.xml").isFile()) return new File(dir, "src/main/AndroidManifest.xml");
        File[] list = dir.listFiles();
        if (list != null) for (File f : list) {
            if (!f.isDirectory() || f.getName().startsWith(".")) continue;
            File m = findManifest(f, depth + 1);
            if (m != null) return m;
        }
        return null;
    }

    private static String slug(String s) {
        String x = s.toLowerCase(Locale.US).replaceAll("[^a-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return x.isEmpty() ? "project" : x;
    }
}
