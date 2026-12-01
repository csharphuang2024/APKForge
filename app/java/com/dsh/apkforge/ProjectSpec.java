package com.dsh.apkforge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class ProjectSpec {
    public String name = "App";
    public String applicationId = "com.example.app";
    public String namespace = "";
    public int versionCode = 1;
    public String versionName = "1.0";
    public int minSdk = 26;
    public int targetSdk = 35;
    public int compileSdk = 35;
    public boolean gradleProject = false;
    public String modulePath = ":";
    public String engine = "auto";

    public File projectRoot;
    public File moduleDir;
    public File manifest;
    public File resDir;
    public File assetsDir;
    public File libsDir;
    public File jniDir;
    public List<File> javaDirs = new ArrayList<>();
    public List<File> kotlinDirs = new ArrayList<>();

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("applicationId", applicationId);
            o.put("versionCode", versionCode);
            o.put("versionName", versionName);
            o.put("minSdk", minSdk);
            o.put("targetSdk", targetSdk);
            o.put("compileSdk", compileSdk);
            o.put("gradleProject", gradleProject);
            o.put("modulePath", modulePath);
            o.put("engine", engine);
            o.put("module", moduleDir == null ? "" : moduleDir.getAbsolutePath());
            o.put("manifest", manifest == null ? "" : manifest.getAbsolutePath());
            o.put("res", resDir == null ? "" : resDir.getAbsolutePath());
            JSONArray ja = new JSONArray();
            for (File f : javaDirs) ja.put(f.getAbsolutePath());
            o.put("java", ja);
            JSONArray jk = new JSONArray();
            for (File f : kotlinDirs) jk.put(f.getAbsolutePath());
            o.put("kotlin", jk);
        } catch (Exception ignored) {}
        return o;
    }
}
