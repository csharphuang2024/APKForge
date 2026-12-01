package com.dsh.apkforge;

import android.Manifest;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.util.Rational;
import android.view.Gravity;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.Window;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {
    private static final int REQ_TREE = 1001;
    private static final int REQ_ZIP = 1002;
    private WebView web;
    private TextView pipView;
    private boolean suppressPip = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(Color.rgb(11, 15, 20));
        w.setNavigationBarColor(Color.rgb(11, 15, 20));
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(11, 15, 20));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("file:///android_asset/")) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Throwable ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new NativeBridge(this, web), "Native");
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        pipView = new TextView(this);
        pipView.setBackgroundColor(Color.rgb(11, 15, 20));
        pipView.setTextColor(Color.rgb(255, 209, 102));
        pipView.setTextSize(14);
        pipView.setGravity(Gravity.CENTER);
        pipView.setPadding(16, 16, 16, 16);
        pipView.setText("APKForge\n保活中");
        pipView.setVisibility(View.GONE);
        root.addView(pipView, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        web.loadUrl("file:///android_asset/ui/index.html");
        requestPerms();
        BuildService.start(this);
    }

    private void requestPerms() {
        try {
            java.util.ArrayList<String> need = new java.util.ArrayList<>();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 2001);
        } catch (Throwable ignored) {}
    }

    public void pickProjectPath() {
        suppressPip = true;
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) { toast("无法打开目录选择器"); }
    }

    public void pickZip() {
        suppressPip = true;
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, REQ_ZIP);
        } catch (Throwable t) { toast("无法打开文件选择器"); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        suppressPip = false;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_TREE) {
            String path = resolveTree(uri);
            if (path == null) toast("无法解析该目录，请手动输入 /sdcard 路径");
            else js("window.onPickedPath(" + JSONObject.quote(path) + ")");
        } else if (requestCode == REQ_ZIP) {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                File f = new File(getCacheDir(), "picked-" + System.currentTimeMillis() + ".zip");
                try (FileOutputStream out = new FileOutputStream(f)) {
                    byte[] b = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                js("window.onPickedZip(" + JSONObject.quote(f.getAbsolutePath()) + ")");
            } catch (Throwable t) {
                toast("读取文件失败: " + t.getMessage());
            }
        }
    }

    private String resolveTree(Uri uri) {
        try {
            String id = DocumentsContract.getTreeDocumentId(uri);
            if (id == null) return null;
            if (id.startsWith("primary:")) return Environment.getExternalStorageDirectory().getAbsolutePath() + "/" + id.substring("primary:".length());
            if (id.startsWith("raw:")) return id.substring(4);
            if (id.startsWith("home:")) return Environment.getExternalStorageDirectory().getAbsolutePath() + "/Documents/" + id.substring("home:".length());
        } catch (Throwable ignored) {}
        return null;
    }

    public void js(final String code) {
        runOnUiThread(() -> { try { web.evaluateJavascript(code, null); } catch (Throwable ignored) {} });
    }

    public void toast(final String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }


    @Override
    protected void onResume() {
        super.onResume();
        suppressPip = false;
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!suppressPip) enterPip();
    }

    private void enterPip() {
        try {
            if (Build.VERSION.SDK_INT < 26 || isInPictureInPictureMode()) return;
            if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
            PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
            b.setAspectRatio(new Rational(1, 1));
            if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(false);
            enterPictureInPictureMode(b.build());
        } catch (Throwable ignored) {}
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        if (pipView != null) {
            pipView.setVisibility(inPip ? View.VISIBLE : View.GONE);
            if (inPip) {
                int port = McpServer.get(this).port();
                boolean online = McpServer.get(this).isRunning();
                pipView.setText("⚒ APKForge\n保活中 · MCP " + (online ? "在线" : "离线") + "\n127.0.0.1:" + port);
            }
        }
        if (web != null) web.setVisibility(inPip ? View.INVISIBLE : View.VISIBLE);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
