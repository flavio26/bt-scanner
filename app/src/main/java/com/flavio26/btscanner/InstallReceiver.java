package com.flavio26.btscanner;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Resultado de la instalación automática (se hace con el juego cerrado, así que no hay pantalla).
 *  Si Android pide confirmación o falla, la próxima vez se usa el diálogo normal. */
public final class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (i == null || !Updater.ACTION_STATUS.equals(i.getAction())) return;
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_SUCCESS) return;
        // nadie va a ver la confirmación (el juego está cerrado): se descarta y la próxima vez se usa el diálogo
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            try { c.getPackageManager().getPackageInstaller().abandonSession(i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)); } catch (Exception ignored) {}
        }
        c.getSharedPreferences("updater", Context.MODE_PRIVATE).edit().putBoolean("silentFailed", true).putLong("lastCheck", 0).apply();
    }
}
