package com.dsh.apkforge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

public class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String buildId = intent.getStringExtra("buildId");
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { context.startActivity(confirm); } catch (Throwable t) { Log.e("APKForge", "confirm install failed", t); }
            }
            update(context, buildId, "waiting_user", null);
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            update(context, buildId, "installed", null);
        } else {
            update(context, buildId, "failed", msg);
        }
    }

    private void update(Context c, String buildId, String st, String error) {
        if (buildId == null) return;
        BuildRecord b = Store.build(c, buildId);
        if (b == null) return;
        b.installStatus = error == null ? st : st + ": " + error;
        Store.updateBuild(c, b);
    }
}
