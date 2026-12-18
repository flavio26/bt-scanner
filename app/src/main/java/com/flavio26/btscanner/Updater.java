package com.flavio26.btscanner;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Actualizador desde GitHub Releases. Al abrir la app comprueba (como mucho cada 3 h) si hay una versión
 * más nueva. Descarga la APK en una sesión de PackageInstaller y verifica su SHA-256 contra SHA256SUMS.txt.
 * - En BT Scanner el modo automático está desactivado: siempre pregunta "Actualizar / Más tarde".
 *   (instalar sola reiniciaría la app y cortaría la conexión con el PC).
 * - Resto de casos, o si el modo automático falló: diálogo "Actualizar / Más tarde" y pantalla de Android.
 * Sin red no hace nada.
 */
final class Updater {
    static final String ACTION_STATUS = "com.flavio26.btscanner.INSTALL_STATUS";
    private static final long CHECK_EVERY_MS = 3L * 60 * 60 * 1000, LATER_MS = 24L * 60 * 60 * 1000;
    private final Activity a;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private String apkUrl, sumsUrl, apkName, remoteVersion;
    private boolean waitingPermission, busy;
    private AlertDialog progress;

    Updater(Activity a) { this.a = a; prefs = a.getSharedPreferences("updater", Activity.MODE_PRIVATE); }

    private String localVersion() {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception e) { return "0"; }
    }

    /** Llamar en onCreate. manual=true ignora los límites de tiempo. */
    void check(final boolean manual) {
        long now = System.currentTimeMillis();
        if (!manual && (now - prefs.getLong("lastCheck", 0) < CHECK_EVERY_MS || now < prefs.getLong("laterUntil", 0))) return;
        if (busy) return;
        busy = true;
        new Thread(new Runnable() { @Override public void run() {
            try {
                JSONObject rel = new JSONObject(new String(get(UpdateLogic.LATEST_API, 256 * 1024), "UTF-8"));
                prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply();
                if (rel.optBoolean("draft") || rel.optBoolean("prerelease")) { done(manual, null); return; }
                final String tag = rel.optString("tag_name");
                dropStaleStaged(tag);
                if (!UpdateLogic.isNewer(tag, localVersion())) { done(manual, "Ya tienes la última versión (" + localVersion() + ")"); return; }
                JSONArray as = rel.optJSONArray("assets");
                String apk = null, sums = null, name = null;
                for (int i = 0; as != null && i < as.length(); i++) {
                    JSONObject o = as.getJSONObject(i); String n = o.optString("name"), u = o.optString("browser_download_url");
                    if (!UpdateLogic.trustedUrl(u)) continue;
                    if (n.endsWith(".apk")) { apk = u; name = n; } else if (n.equals("SHA256SUMS.txt")) sums = u;
                }
                if (apk == null || sums == null) { done(manual, null); return; }
                apkUrl = apk; sumsUrl = sums; apkName = name; remoteVersion = tag.replaceFirst("^[vV]", "");
                if (prefs.getInt("stagedId", -1) >= 0) { done(manual, "BT Scanner " + remoteVersion + " ya está descargada: se instalará al salir de la app"); return; }
                // Escáner: nunca se instala solo (cortaría la conexión a mitad de turno); siempre se pregunta.
                final String notes = UpdateLogic.notes(rel.optString("body"));
                ui.post(new Runnable() { @Override public void run() { busy = false; offer(notes); } });
            } catch (Exception e) { done(manual, manual ? "No se pudo comprobar (¿sin conexión?)" : null); }
        }}).start();
    }
    private void done(final boolean manual, final String msg) {
        ui.post(new Runnable() { @Override public void run() { busy = false; if (manual && msg != null) toast(msg); } });
    }

    private void offer(String notes) {
        if (a.isFinishing()) return;
        new AlertDialog.Builder(a)
            .setTitle("Nueva versión de BT Scanner")
            .setMessage("Hay una versión nueva: " + remoteVersion + " (tienes la " + localVersion() + ").\n\n" + notes + "\n\nTus ajustes se conservan.")
            .setPositiveButton("Actualizar", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { start(); } })
            .setNegativeButton("Más tarde", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { prefs.edit().putLong("laterUntil", System.currentTimeMillis() + LATER_MS).apply(); } })
            .setCancelable(true).show();
    }

    private void start() {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a).setTitle("Un permiso, solo una vez")
                .setMessage("Para actualizarse, Android necesita que permitas a BT Scanner instalar apps. Activa el interruptor y vuelve a la app.")
                .setPositiveButton("Abrir ajustes", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { 
                    waitingPermission = true;
                    a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
                } })
                .setNegativeButton("Cancelar", null).show();
            return;
        }
        download();
    }

    /** Llamar en onResume: si volvemos de Ajustes con el permiso concedido, seguimos. */
    void onResume() {
        if (waitingPermission && a.getPackageManager().canRequestPackageInstalls()) { waitingPermission = false; download(); }
    }

    private void download() {
        if (busy) return;
        busy = true;
        progress = new AlertDialog.Builder(a).setTitle("Descargando BT Scanner " + remoteVersion).setMessage("Preparando…").setCancelable(false).show();
        new Thread(new Runnable() { @Override public void run() {
            PackageInstaller.Session session = null;
            try {
                PackageInstaller pi = a.getPackageManager().getPackageInstaller();
                int id = pi.createSession(params(false));
                prefs.edit().putInt("dialogSessionId", id).apply();
                session = pi.openSession(id);
                write(session, true);
                Intent cb = new Intent(a, MainActivity.class).setAction(ACTION_STATUS);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                session.commit(PendingIntent.getActivity(a, 7, cb, flags).getIntentSender());
                session.close(); session = null;
                ui.post(new Runnable() { @Override public void run() { dismiss(); busy = false; } });
            } catch (final Exception e) {
                if (session != null) session.abandon();
                ui.post(new Runnable() { @Override public void run() { dismiss(); busy = false; toast("No se pudo actualizar: " + e.getMessage()); } });
            }
        }}).start();
    }

    /** Modo automático (ya en un hilo de fondo): descarga y verifica sin preguntar; NO instala todavía. */
    private void stage() {
        PackageInstaller.Session session = null;
        int id = -1;
        try {
            PackageInstaller pi = a.getPackageManager().getPackageInstaller();
            id = pi.createSession(params(true));
            session = pi.openSession(id);
            write(session, false);
            session.close(); session = null;
            prefs.edit().putInt("stagedId", id).putString("stagedVersion", remoteVersion).apply();
            final String v = remoteVersion;
            ui.post(new Runnable() { @Override public void run() { busy = false; toast("BT Scanner " + v + " descargada. Se instalará sola cuando salgas de la app."); } });
        } catch (Exception e) {
            if (session != null) session.abandon();
            else if (id >= 0) { try { a.getPackageManager().getPackageInstaller().abandonSession(id); } catch (Exception ignored) {} }
            prefs.edit().putBoolean("silentFailed", true).apply(); // no volver a bajarla en silencio cada 3 h
            done(false, null);
        }
    }

    /** Llamar en onStop: si hay una actualización preparada, se instala ahora (no se usa en BT Scanner). */
    synchronized void commitStaged() {
        int id = prefs.getInt("stagedId", -1);
        if (id < 0) return;
        prefs.edit().remove("stagedId").remove("stagedVersion").apply();
        PackageInstaller.Session session = null;
        try {
            PackageInstaller pi = a.getPackageManager().getPackageInstaller();
            if (pi.getSessionInfo(id) == null) return;
            session = pi.openSession(id);
            Intent cb = new Intent(a, InstallReceiver.class).setAction(ACTION_STATUS);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(a, 8, cb, flags).getIntentSender());
            session.close();
        } catch (Exception e) {
            if (session != null) session.abandon();
            prefs.edit().putBoolean("silentFailed", true).putLong("lastCheck", 0).apply();
        }
    }

    /** Descarta una descarga preparada que ya no sirve (instalada, o hay otra versión más nueva). */
    private synchronized void dropStaleStaged(String remoteTag) {
        int id = prefs.getInt("stagedId", -1);
        if (id < 0) return;
        boolean exists = false;
        try { exists = a.getPackageManager().getPackageInstaller().getSessionInfo(id) != null; } catch (Exception ignored) {}
        if (exists && UpdateLogic.stagedUsable(prefs.getString("stagedVersion", null), remoteTag, localVersion())) return;
        if (exists) { try { a.getPackageManager().getPackageInstaller().abandonSession(id); } catch (Exception ignored) {} }
        prefs.edit().remove("stagedId").remove("stagedVersion").apply();
    }

    private PackageInstaller.SessionParams params(boolean auto) {
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(a.getPackageName());
        if (auto && Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        return p;
    }

    /** Descarga la APK dentro de la sesión y comprueba su SHA-256. */
    private void write(PackageInstaller.Session session, boolean showProgress) throws Exception {
        String expected = UpdateLogic.expectedSha(new String(get(sumsUrl, 16 * 1024), "UTF-8"), apkName);
        if (expected == null) throw new Exception("Falta la huella SHA-256 de la descarga");
        HttpURLConnection c = open(apkUrl);
        long total = c.getContentLengthLong();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = c.getInputStream(); OutputStream out = session.openWrite("btscanner.apk", 0, total > 0 ? total : -1)) {
            byte[] buf = new byte[64 * 1024]; long got = 0; int n, lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                if ((got += n) > 200L * 1024 * 1024) throw new Exception("Descarga demasiado grande");
                md.update(buf, 0, n); out.write(buf, 0, n);
                final int pct = total > 0 ? (int) (got * 100 / total) : -1;
                if (showProgress && pct != lastPct) { lastPct = pct; final long g = got; ui.post(new Runnable() { @Override public void run() { if (progress != null) progress.setMessage(pct >= 0 ? pct + " %" : (g / 1024) + " KB"); } }); }
            }
            session.fsync(out);
        } finally { c.disconnect(); }
        if (!UpdateLogic.hex(md.digest()).equals(expected)) throw new Exception("La descarga no coincide con la huella SHA-256");
    }

    /** Al abrir: si la versión instalada cambió desde la última vez, avisa de que se actualizó. */
    void greetIfUpdated() {
        String now = localVersion(), before = prefs.getString("seenVersion", null);
        prefs.edit().putString("seenVersion", now).apply();
        if (before != null && UpdateLogic.isNewer(now, before)) { prefs.edit().remove("silentFailed").apply(); toast("¡BT Scanner se ha actualizado a la " + now + "!"); }
    }

    /** Llamar desde onNewIntent con el resultado de PackageInstaller. */
    @SuppressWarnings("deprecation")
    boolean handle(Intent i) {
        if (i == null || !ACTION_STATUS.equals(i.getAction())) return false;
        // solo resultados de la sesión que abrimos nosotros (la Activity es pública)
        int sid = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2);
        if (sid < 0 || sid != prefs.getInt("dialogSessionId", -1)) return true;
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { a.startActivity(confirm); } catch (Exception e) { toast("No se pudo abrir el instalador"); } }
        } else if (st != PackageInstaller.STATUS_SUCCESS) {
            String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            toast(st == PackageInstaller.STATUS_FAILURE_ABORTED ? "Actualización cancelada" : "No se pudo instalar" + (m != null ? ": " + m : ""));
        }
        return true;
    }

    private void dismiss() { if (progress != null) { try { progress.dismiss(); } catch (Exception ignored) {} progress = null; } }
    private void toast(String m) { Toast.makeText(a, m, Toast.LENGTH_LONG).show(); }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(20000); c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "BTScanner-Updater");
        c.setRequestProperty("Accept", url.startsWith("https://api.github.com/") ? "application/vnd.github+json" : "application/octet-stream");
        if (!"https".equals(c.getURL().getProtocol())) throw new Exception("Solo HTTPS");
        int code = c.getResponseCode();
        if (code != 200) { c.disconnect(); throw new Exception("HTTP " + code); }
        if (!"https".equals(c.getURL().getProtocol())) { c.disconnect(); throw new Exception("Solo HTTPS"); }
        return c;
    }
    private static byte[] get(String url, int max) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > max) throw new Exception("Respuesta demasiado grande"); }
            return o.toByteArray();
        } finally { c.disconnect(); }
    }
}
