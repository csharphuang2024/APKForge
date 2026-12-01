package com.dsh.apkforge;

import org.json.JSONObject;

public class BuildRecord {
    public String id;
    public String projectId;
    public String projectName;
    public String appId = "";
    public String variant = "debug";
    public String status = "queued"; // queued, running, success, failed, cancelled
    public String step = "排队中";
    public int progress = 0;
    public long startedAt;
    public long finishedAt;
    public String apkPath = "";
    public String logPath = "";
    public String error = "";
    public String installStatus = "";
    public String engine = "lite";
    public long apkSize = 0;

    public boolean isDone() {
        return "success".equals(status) || "failed".equals(status) || "cancelled".equals(status);
    }

    public static BuildRecord from(JSONObject o) {
        BuildRecord b = new BuildRecord();
        b.id = o.optString("id");
        b.projectId = o.optString("projectId");
        b.projectName = o.optString("projectName");
        b.appId = o.optString("appId", "");
        b.variant = o.optString("variant", "debug");
        b.status = o.optString("status", "queued");
        b.step = o.optString("step", "");
        b.progress = o.optInt("progress");
        b.startedAt = o.optLong("startedAt");
        b.finishedAt = o.optLong("finishedAt");
        b.apkPath = o.optString("apkPath", "");
        b.logPath = o.optString("logPath", "");
        b.error = o.optString("error", "");
        b.installStatus = o.optString("installStatus", "");
        b.engine = o.optString("engine", "lite");
        b.apkSize = o.optLong("apkSize");
        return b;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("projectId", projectId);
            o.put("projectName", projectName);
            o.put("appId", appId);
            o.put("variant", variant);
            o.put("status", status);
            o.put("step", step);
            o.put("progress", progress);
            o.put("startedAt", startedAt);
            o.put("finishedAt", finishedAt);
            o.put("apkPath", apkPath);
            o.put("logPath", logPath);
            o.put("error", error);
            o.put("installStatus", installStatus);
            o.put("engine", engine);
            o.put("apkSize", apkSize);
        } catch (Exception ignored) {}
        return o;
    }
}
