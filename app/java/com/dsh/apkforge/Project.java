package com.dsh.apkforge;

import org.json.JSONObject;

public class Project {
    public String id;
    public String name;
    public String path;
    public String source; // local, zip, git
    public String appId = "";
    public String lastStatus = "none";
    public long addedAt;
    public long lastBuildAt;

    public static Project from(JSONObject o) {
        Project p = new Project();
        p.id = o.optString("id");
        p.name = o.optString("name");
        p.path = o.optString("path");
        p.source = o.optString("source", "local");
        p.appId = o.optString("appId", "");
        p.lastStatus = o.optString("lastStatus", "none");
        p.addedAt = o.optLong("addedAt");
        p.lastBuildAt = o.optLong("lastBuildAt");
        return p;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("path", path);
            o.put("source", source);
            o.put("appId", appId);
            o.put("lastStatus", lastStatus);
            o.put("addedAt", addedAt);
            o.put("lastBuildAt", lastBuildAt);
        } catch (Exception ignored) {}
        return o;
    }
}
