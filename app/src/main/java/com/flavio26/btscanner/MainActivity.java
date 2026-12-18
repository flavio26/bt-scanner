package com.flavio26.btscanner;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Pantalla del escáner: cámara + gatillo, envía cada lectura al PC por Bluetooth LE. */
public final class MainActivity extends Activity implements BleServer.Listener, SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int REQ_PERMS = 1, REQ_BT_ON = 2;
    private static final int NOT_SENT = 0, SENT = 1, ACK_OK = 2, ACK_ERR = 3, NO_ACK = 4;
    private static final int C_BG = 0xFF0F1419, C_PANEL = 0xFF1A222C, C_ORANGE = 0xFFFF9900, C_GREEN = 0xFF2ECC71,
        C_AMBER = 0xFFF5B041, C_RED = 0xFFE74C3C, C_GREY = 0xFF8A97A6, C_TEXT = 0xFFECF0F3;

    private static final class Item {
        final int id; final String code, format; final long time;
        int status; String msg = "";
        Item(int id, String code, String format) { this.id = id; this.code = code; this.format = format; time = System.currentTimeMillis(); }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private BleServer ble;
    private Decoder decoder;
    private HandlerThread decodeThread;
    private Handler decodeH;
    private SharedPreferences prefs;
    private Updater updater;
    private ToneGenerator tone;
    private Vibrator vibrator;

    private Camera cam;
    private int pw, ph, displayOrientation;
    private boolean surfaceReady, decoding, scanning, torch, paused = true, autoFocusMode;
    private long downAt, lastCodeAt, candidateAt, lastBack;
    private String lastCode, candidate;
    private int nextId = (int) ((System.currentTimeMillis() / 1000) % 100000000L) * 10;
    private final List<Item> items = new ArrayList<Item>();

    private TextView statusText, statusDot, pageText, lastCodeView, lastInfoView, modeChip, torchBtn;
    private LinearLayout historyList, statusPill;
    private CameraBox camBox;
    private SurfaceView surface;
    private ViewfinderView finder;
    private EditText manual;
    private Button trigger;

    private final Runnable scanTimeout = new Runnable() { @Override public void run() { if (!prefs.getBoolean("continuous", false)) stopScanning(); } };

    // ---------------------------------------------------------------- ciclo de vida
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        prefs = getSharedPreferences("scanner", MODE_PRIVATE);
        ble = BleServer.get(this);
        ble.setVersion(version());
        ble.addListener(this);
        decoder = new Decoder();
        decodeThread = new HandlerThread("decoder");
        decodeThread.start();
        decodeH = new Handler(decodeThread.getLooper());
        try { tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90); } catch (RuntimeException e) { tone = null; }
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        setContentView(buildUi());
        updateStatus();
        renderHistory();
        askPermissions();
        updater = new Updater(this);
        updater.greetIfUpdated();
        updater.check(false);
        updater.handle(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); updater.handle(i); }

    @Override protected void onResume() {
        super.onResume();
        paused = false;
        updateStatus();
        openCamera();
        updater.onResume();
        if (btPermsOk()) ble.start();
        if (prefs.getBoolean("continuous", false)) startScanning();
    }

    @Override protected void onPause() {
        paused = true;
        stopScanning();
        releaseCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        ble.removeListener(this);
        if (isFinishing()) shutdown(false);
        if (decodeThread != null) decodeThread.quitSafely();
        if (tone != null) tone.release();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        long now = SystemClock.uptimeMillis();
        if (now - lastBack < 2500) { super.onBackPressed(); return; }
        lastBack = now;
        toast("Pulsa atrás otra vez para cerrar y apagar el escáner");
    }

    private void shutdown(boolean finishToo) {
        try { startService(new Intent(this, ScanService.class).setAction(ScanService.ACTION_STOP)); } catch (RuntimeException e) { /* sin servicio */ }
        ble.stop();
        if (finishToo) finish();
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // ---------------------------------------------------------------- permisos y Bluetooth
    private boolean granted(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    private boolean btPermsOk() {
        return Build.VERSION.SDK_INT < 31 || (granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_ADVERTISE));
    }
    private void askPermissions() {
        List<String> need = new ArrayList<String>();
        if (!granted(Manifest.permission.CAMERA)) need.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 31) {
            if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) need.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (!granted(Manifest.permission.BLUETOOTH_ADVERTISE)) need.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        }
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) afterPermissions();
        else requestPermissions(need.toArray(new String[0]), REQ_PERMS);
    }
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == REQ_PERMS) afterPermissions();
    }
    private void afterPermissions() {
        openCamera();
        if (!btPermsOk()) { updateStatus(); return; }
        BluetoothAdapter ad = ble.adapter();
        if (ad != null && !ad.isEnabled()) {
            try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON); } catch (RuntimeException e) { toast("Enciende el Bluetooth del móvil"); }
        }
        startBle();
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_BT_ON) startBle();
    }
    private void startBle() {
        try { startService(new Intent(this, ScanService.class)); } catch (RuntimeException e) { /* sin servicio: el servidor vive con la app abierta */ }
        ble.start();
        updateStatus();
    }

    @Override public void onBleState() { updateStatus(); }

    @Override public void onCommand(String[] f) {
        if (f.length >= 3 && "A".equals(f[0])) {
            int id;
            try { id = Integer.parseInt(f[1]); } catch (NumberFormatException e) { return; }
            for (Item it : items) if (it.id == id) {
                boolean ok = !"err".equals(f[2]);
                it.status = ok ? ACK_OK : ACK_ERR;
                it.msg = f.length >= 4 ? f[3] : "";
                if (!ok) feedback(false);
                renderHistory();
                break;
            }
        } else if (f.length >= 2 && "M".equals(f[0])) {
            toast(f[1]);
        }
    }

    private void updateStatus() {
        if (statusText == null) return;
        int s = ble.state();
        int color; String label;
        if (!btPermsOk()) { color = C_RED; label = "Sin permiso"; }
        else if (s == BleServer.CONNECTED) { color = C_GREEN; label = "Conectado"; }
        else if (s == BleServer.WAITING || s == BleServer.STARTING) { color = C_AMBER; label = s == BleServer.WAITING ? "Esperando PC" : "Conectando"; }
        else if (s == BleServer.OFF) { color = C_GREY; label = "Bluetooth apagado"; }
        else { color = C_RED; label = "Error"; }
        statusDot.setTextColor(color);
        statusText.setText(label);
        String d = !btPermsOk() ? "Toca aquí para dar permiso de Bluetooth" : ble.detail();
        if (s == BleServer.WAITING && btPermsOk()) {
            String name = null;
            try { BluetoothAdapter ad = ble.adapter(); name = ad == null ? null : ad.getName(); } catch (SecurityException ignored) {}
            d = "Esperando al PC · en Chrome aparece como \"" + (name == null ? "este móvil" : name) + "\"";
        }
        pageText.setText(d);
    }

    // ---------------------------------------------------------------- escaneo
    private void triggerDown() {
        if (prefs.getBoolean("continuous", false)) { if (scanning) stopScanning(); else startScanning(); return; }
        downAt = SystemClock.uptimeMillis();
        startScanning();
    }
    private void triggerUp() {
        if (prefs.getBoolean("continuous", false)) return;
        if (SystemClock.uptimeMillis() - downAt > 400) stopScanning(); // mantener pulsado = escanea mientras pulsas
        // toque corto: sigue escaneando hasta leer algo o 6 s
    }
    private void startScanning() {
        if (cam == null) { openCamera(); if (cam == null) { toast(granted(Manifest.permission.CAMERA) ? "La cámara no está disponible" : "Falta permiso de cámara"); return; } }
        scanning = true;
        candidate = null;
        finder.setScanning(true);
        trigger.setText(prefs.getBoolean("continuous", false) ? "PAUSAR" : "ESCANEANDO…");
        setTriggerColor(true);
        ui.removeCallbacks(scanTimeout);
        if (!prefs.getBoolean("continuous", false)) ui.postDelayed(scanTimeout, 6000);
        if (autoFocusMode) focusOnce();
    }
    private void stopScanning() {
        scanning = false;
        ui.removeCallbacks(scanTimeout);
        if (finder != null) finder.setScanning(false);
        if (trigger != null) { trigger.setText(prefs.getBoolean("continuous", false) ? "REANUDAR" : "SCAN"); setTriggerColor(false); }
    }

    @Override public void onPreviewFrame(final byte[] data, final Camera c) {
        if (!scanning || decoding || cam == null || data == null) { try { c.addCallbackBuffer(data); } catch (RuntimeException ignored) {} return; }
        decoding = true;
        final int w = pw, h = ph;
        final int[] crop = cropSize();
        decodeH.post(new Runnable() { @Override public void run() {
            Decoder.Hit hit = null;
            try { hit = decoder.decode(data, w, h, crop[0], crop[1]); } catch (Throwable t) { hit = null; }
            final Decoder.Hit fh = hit;
            ui.post(new Runnable() { @Override public void run() {
                decoding = false;
                if (cam == c) { try { c.addCallbackBuffer(data); } catch (RuntimeException ignored) {} }
                if (fh != null) onHit(fh);
            } });
        } });
    }

    /** Tamaño del recorte en el fotograma que corresponde al marco naranja (con margen). */
    private int[] cropSize() {
        float fx = Math.min(1f, ViewfinderView.BOX_W * camBox.visibleWidthFraction() * 1.1f);
        float fy = Math.min(1f, ViewfinderView.BOX_H * camBox.visibleHeightFraction() * 1.15f);
        if (displayOrientation % 180 != 0) return new int[] {(int) (pw * fy), (int) (ph * fx)};
        return new int[] {(int) (pw * fx), (int) (ph * fy)};
    }

    private void onHit(Decoder.Hit hit) {
        if (!scanning) return;
        long now = SystemClock.uptimeMillis();
        if (Protocol.needsConfirm(hit.format)) { // formatos propensos a falsas lecturas: dos lecturas iguales seguidas
            if (!hit.text.equals(candidate) || now - candidateAt > 900) { candidate = hit.text; candidateAt = now; return; }
        }
        candidate = null;
        boolean continuous = prefs.getBoolean("continuous", false);
        if (continuous && Protocol.isRepeat(hit.text, now, lastCode, lastCodeAt, 2500)) { lastCodeAt = now; return; }
        lastCode = hit.text; lastCodeAt = now;
        if (!continuous) stopScanning();
        sendScan(hit.text, hit.format, true);
    }

    private void sendScan(String code, String format, boolean beep) {
        final Item it = new Item(++nextId, code, format);
        boolean sent = ble.send(Protocol.scanMsg(it.id, format, code));
        it.status = sent ? SENT : NOT_SENT;
        items.add(0, it);
        while (items.size() > 40) items.remove(items.size() - 1);
        if (beep) feedback(sent);
        renderHistory();
        if (sent) watchAck(it);
    }

    private void resend(final Item it) {
        boolean sent = ble.send(Protocol.scanMsg(it.id, it.format, it.code));
        it.status = sent ? SENT : NOT_SENT; it.msg = "";
        feedback(sent);
        renderHistory();
        if (sent) watchAck(it);
    }

    private void watchAck(final Item it) {
        ui.postDelayed(new Runnable() { @Override public void run() { if (it.status == SENT) { it.status = NO_ACK; renderHistory(); } } }, 4000);
    }

    @SuppressWarnings("deprecation")
    private void feedback(boolean ok) {
        if (finder != null) finder.flash(ok);
        if (prefs.getBoolean("sound", true) && tone != null) {
            try { tone.startTone(ok ? ToneGenerator.TONE_PROP_BEEP : ToneGenerator.TONE_SUP_ERROR, ok ? 120 : 350); } catch (RuntimeException ignored) {}
        }
        if (prefs.getBoolean("vibrate", true) && vibrator != null) {
            try {
                if (ok) vibrator.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE));
                else vibrator.vibrate(VibrationEffect.createWaveform(new long[] {0, 90, 70, 90, 70, 90}, -1));
            } catch (RuntimeException ignored) {}
        }
    }

    // ---------------------------------------------------------------- cámara
    @Override public void surfaceCreated(SurfaceHolder h) { surfaceReady = true; openCamera(); }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {}
    @Override public void surfaceDestroyed(SurfaceHolder h) { surfaceReady = false; releaseCamera(); }

    @SuppressWarnings("deprecation")
    private void openCamera() {
        if (finder != null && !granted(Manifest.permission.CAMERA)) { finder.setHint("Sin permiso de cámara · usa la entrada manual"); return; }
        if (cam != null || !surfaceReady || paused) return;
        try {
            int id = -1;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { id = i; break; }
            }
            if (id < 0 && Camera.getNumberOfCameras() > 0) id = 0;
            if (id < 0) { finder.setHint("Este móvil no tiene cámara"); return; }
            Camera.getCameraInfo(id, info);
            cam = Camera.open(id);
            Camera.Parameters p = cam.getParameters();
            Camera.Size best = chooseSize(p.getSupportedPreviewSizes());
            if (best != null) p.setPreviewSize(best.width, best.height);
            List<String> fm = p.getSupportedFocusModes();
            autoFocusMode = false;
            if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            else if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) { p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO); autoFocusMode = true; }
            try { cam.setParameters(p); } catch (RuntimeException e) { /* algunos móviles rechazan combinaciones: valores por defecto */ }
            Camera.Size s = cam.getParameters().getPreviewSize();
            pw = s.width; ph = s.height;
            int degrees;
            switch (getWindowManager().getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90: degrees = 90; break;
                case Surface.ROTATION_180: degrees = 180; break;
                case Surface.ROTATION_270: degrees = 270; break;
                default: degrees = 0;
            }
            displayOrientation = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                ? (360 - (info.orientation + degrees) % 360) % 360 : (info.orientation - degrees + 360) % 360;
            cam.setDisplayOrientation(displayOrientation);
            camBox.setPreviewAspect(pw, ph, displayOrientation % 180 != 0);
            cam.setPreviewDisplay(surface.getHolder());
            int size = pw * ph * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            for (int i = 0; i < 3; i++) cam.addCallbackBuffer(new byte[size]);
            cam.setPreviewCallbackWithBuffer(this);
            cam.startPreview();
            applyTorch();
            finder.setHint("Pulsa SCAN o un botón de volumen");
        } catch (Exception e) {
            releaseCamera();
            finder.setHint("No se pudo abrir la cámara");
        }
    }

    @SuppressWarnings("deprecation")
    private Camera.Size chooseSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = null; long bestScore = Long.MAX_VALUE;
        for (Camera.Size s : sizes) {
            long area = (long) s.width * s.height;
            long score = Math.abs(area - 1280L * 720L);
            if (s.width < 640) score += 10000000L;
            if (area > 1920L * 1080L) score += 5000000L;
            if (score < bestScore) { bestScore = score; best = s; }
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    private void releaseCamera() {
        if (cam == null) return;
        try { cam.setPreviewCallbackWithBuffer(null); cam.stopPreview(); } catch (RuntimeException ignored) {}
        try { cam.release(); } catch (RuntimeException ignored) {}
        cam = null; decoding = false;
    }

    @SuppressWarnings("deprecation")
    private void applyTorch() {
        if (cam != null) {
            try {
                Camera.Parameters p = cam.getParameters();
                List<String> fl = p.getSupportedFlashModes();
                if (fl == null || !fl.contains(Camera.Parameters.FLASH_MODE_TORCH)) { if (torch) toast("Este móvil no tiene linterna"); torch = false; }
                else { p.setFlashMode(torch ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF); cam.setParameters(p); }
            } catch (RuntimeException ignored) {}
        }
        if (torchBtn != null) torchBtn.setTextColor(torch ? C_ORANGE : C_TEXT);
    }

    @SuppressWarnings("deprecation")
    private void focusOnce() {
        if (cam == null) return;
        try {
            cam.cancelAutoFocus();
            cam.autoFocus(new Camera.AutoFocusCallback() { @Override public void onAutoFocus(boolean success, Camera c) {
                if (!autoFocusMode) ui.postDelayed(new Runnable() { @Override public void run() { try { if (cam != null) cam.cancelAutoFocus(); } catch (RuntimeException ignored) {} } }, 1500);
                else if (scanning) ui.postDelayed(new Runnable() { @Override public void run() { if (scanning) focusOnce(); } }, 1800);
            } });
        } catch (RuntimeException ignored) {}
    }

    // ---------------------------------------------------------------- teclas de volumen = gatillo
    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (isTriggerKey(keyCode)) { if (e.getRepeatCount() == 0) triggerDown(); return true; }
        return super.onKeyDown(keyCode, e);
    }
    @Override public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (isTriggerKey(keyCode)) { triggerUp(); return true; }
        return super.onKeyUp(keyCode, e);
    }
    private boolean isTriggerKey(int k) {
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) return prefs.getBoolean("volumeTrigger", true);
        if (manual != null && manual.hasFocus()) return false;
        return k == KeyEvent.KEYCODE_CAMERA || k == KeyEvent.KEYCODE_BUTTON_R1 || k == KeyEvent.KEYCODE_BUTTON_L1;
    }

    // ---------------------------------------------------------------- interfaz
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radiusDp)); return g;
    }
    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private void setTriggerColor(boolean active) {
        if (trigger != null) trigger.setBackground(round(active ? 0xFFE67E00 : C_ORANGE, 18));
    }
    private View chip(String s) {
        TextView t = text(s, 12, C_TEXT, true);
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        t.setBackground(round(0xAA000000, 12));
        return t;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @SuppressWarnings("deprecation")
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });

        // barra superior
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(8), dp(4), dp(2));
        top.addView(text("BT Scanner", 19, C_TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusPill = new LinearLayout(this);
        statusPill.setGravity(Gravity.CENTER_VERTICAL);
        statusPill.setPadding(dp(10), dp(5), dp(12), dp(5));
        statusPill.setBackground(round(C_PANEL, 14));
        statusDot = text("●", 13, C_GREY, false);
        statusText = text("", 13, C_TEXT, true);
        statusPill.addView(statusDot);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.leftMargin = dp(6);
        statusPill.addView(statusText, stp);
        View.OnClickListener statusTap = new View.OnClickListener() { @Override public void onClick(View v) { onStatusTap(); } };
        statusPill.setOnClickListener(statusTap);
        top.addView(statusPill);
        TextView menu = text("⋮", 24, C_TEXT, true);
        menu.setPadding(dp(12), 0, dp(10), 0);
        menu.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showMenu(v); } });
        top.addView(menu);
        root.addView(top);
        pageText = text("", 12, C_GREY, false);
        pageText.setPadding(dp(14), 0, dp(14), dp(8));
        pageText.setSingleLine(true); pageText.setEllipsize(TextUtils.TruncateAt.END);
        pageText.setOnClickListener(statusTap);
        root.addView(pageText);

        // cámara
        FrameLayout camWrap = new FrameLayout(this);
        camBox = new CameraBox(this);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        camBox.addView(surface);
        finder = new ViewfinderView(this);
        camBox.addView(finder);
        camBox.setBackgroundColor(Color.BLACK);
        camBox.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { focusOnce(); } });
        camWrap.addView(camBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modeChip = (TextView) chip("");
        modeChip.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleContinuous(); } });
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        mlp.setMargins(dp(10), dp(10), 0, 0);
        camWrap.addView(modeChip, mlp);
        torchBtn = (TextView) chip("Linterna");
        torchBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { torch = !torch; applyTorch(); } });
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.RIGHT);
        tlp.setMargins(0, dp(10), dp(10), 0);
        camWrap.addView(torchBtn, tlp);
        camWrap.setClipToOutline(true);
        camWrap.setBackground(round(Color.BLACK, 14));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f);
        clp.setMargins(dp(10), 0, dp(10), 0);
        root.addView(camWrap, clp);

        // última lectura
        LinearLayout last = new LinearLayout(this);
        last.setOrientation(LinearLayout.VERTICAL);
        last.setPadding(dp(14), dp(10), dp(14), dp(6));
        lastCodeView = text("—", 22, C_TEXT, true);
        lastCodeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        lastCodeView.setSingleLine(true); lastCodeView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        lastInfoView = text("Aún no has escaneado nada", 13, C_GREY, false);
        last.addView(lastCodeView); last.addView(lastInfoView);
        root.addView(last);

        // historial
        ScrollView sv = new ScrollView(this);
        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        sv.addView(historyList);
        sv.setBackground(round(C_PANEL, 12));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.55f);
        hlp.setMargins(dp(10), 0, dp(10), dp(6));
        root.addView(sv, hlp);

        // entrada manual
        LinearLayout man = new LinearLayout(this);
        man.setPadding(dp(10), 0, dp(10), dp(8));
        man.setGravity(Gravity.CENTER_VERTICAL);
        manual = new EditText(this);
        manual.setHint("Escribir código a mano");
        manual.setHintTextColor(C_GREY); manual.setTextColor(C_TEXT); manual.setTextSize(15);
        manual.setSingleLine(true);
        manual.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        manual.setImeOptions(EditorInfo.IME_ACTION_SEND);
        manual.setBackground(round(C_PANEL, 10));
        manual.setPadding(dp(12), dp(8), dp(12), dp(8));
        manual.setOnEditorActionListener(new TextView.OnEditorActionListener() { @Override public boolean onEditorAction(TextView v, int a, KeyEvent e) { sendManual(); return true; } });
        man.addView(manual, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button send = new Button(this);
        send.setText("Enviar"); send.setTextColor(C_TEXT); send.setAllCaps(false);
        send.setBackground(round(0xFF2C3A4A, 10));
        send.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendManual(); } });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        slp.leftMargin = dp(8);
        man.addView(send, slp);
        root.addView(man);

        // gatillo
        trigger = new Button(this);
        trigger.setText("SCAN");
        trigger.setTextSize(24);
        trigger.setTypeface(Typeface.DEFAULT_BOLD);
        trigger.setTextColor(0xFF111111);
        setTriggerColor(false);
        trigger.setOnTouchListener(new View.OnTouchListener() { @Override public boolean onTouch(View v, MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { v.setPressed(true); triggerDown(); }
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { v.setPressed(false); triggerUp(); if (a == MotionEvent.ACTION_UP) v.performClick(); }
            return true;
        } });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(86));
        glp.setMargins(dp(10), 0, dp(10), dp(10));
        root.addView(trigger, glp);
        refreshModeChip();
        return root;
    }

    private void refreshModeChip() {
        boolean c = prefs.getBoolean("continuous", false);
        modeChip.setText(c ? "Modo: continuo" : "Modo: gatillo");
        if (!scanning) trigger.setText(c ? "REANUDAR" : "SCAN");
    }

    private void toggleContinuous() {
        boolean c = !prefs.getBoolean("continuous", false);
        prefs.edit().putBoolean("continuous", c).apply();
        refreshModeChip();
        if (c) startScanning(); else stopScanning();
        toast(c ? "Modo continuo: lee todo lo que pase por el marco" : "Modo gatillo: pulsa SCAN para cada lectura");
    }

    private void sendManual() {
        String code = Protocol.clean(manual.getText().toString());
        if (code.length() == 0) return;
        sendScan(code, "MANUAL", true);
        manual.setText("");
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(manual.getWindowToken(), 0);
        manual.clearFocus();
    }

    private void renderHistory() {
        if (historyList == null) return;
        historyList.removeAllViews();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        if (items.isEmpty()) {
            TextView t = text("Las lecturas aparecerán aquí. Toca una para volver a enviarla.", 13, C_GREY, false);
            t.setPadding(dp(12), dp(12), dp(12), dp(12));
            historyList.addView(t);
            lastCodeView.setText("—");
            lastInfoView.setText("Aún no has escaneado nada");
            lastInfoView.setTextColor(C_GREY);
            return;
        }
        Item first = items.get(0);
        lastCodeView.setText(first.code);
        lastInfoView.setText(label(first.format) + " · " + statusLabel(first));
        lastInfoView.setTextColor(statusColor(first));
        for (final Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(7), dp(12), dp(7));
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(text("●", 11, statusColor(it), false));
            TextView code = text(it.code, 15, C_TEXT, true);
            code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            code.setSingleLine(true); code.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cl.leftMargin = dp(8);
            line.addView(code, cl);
            line.addView(text(hm.format(new Date(it.time)), 12, C_GREY, false));
            row.addView(line);
            TextView st = text(label(it.format) + " · " + statusLabel(it), 12, statusColor(it), false);
            st.setPadding(dp(19), dp(1), 0, 0);
            st.setSingleLine(true); st.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(st);
            row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { resend(it); } });
            historyList.addView(row);
        }
    }

    private static String label(String f) {
        if ("MANUAL".equals(f)) return "Manual";
        return f == null ? "" : f.replace("_", "-");
    }
    private String statusLabel(Item it) {
        switch (it.status) {
            case SENT: return "Enviando…";
            case ACK_OK: return it.msg.length() > 0 ? it.msg : "Recibido en el PC";
            case ACK_ERR: return "PC: " + (it.msg.length() > 0 ? it.msg : "error");
            case NO_ACK: return "Enviado, sin confirmación del PC";
            default: return "No enviado: no hay PC conectado (toca para reenviar)";
        }
    }
    private int statusColor(Item it) {
        switch (it.status) {
            case ACK_OK: return C_GREEN;
            case SENT: case NO_ACK: return C_AMBER;
            default: return C_RED;
        }
    }

    private void onStatusTap() {
        if (!btPermsOk()) { askPermissions(); return; }
        BluetoothAdapter ad = ble.adapter();
        if (ad != null && !ad.isEnabled()) {
            try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON); } catch (RuntimeException e) { toast("Enciende el Bluetooth del móvil"); }
            return;
        }
        if (ble.state() == BleServer.ERROR) { ble.stop(); startBle(); toast("Reiniciando Bluetooth…"); return; }
        showHelp();
    }

    private void showMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, "Modo continuo").setCheckable(true).setChecked(prefs.getBoolean("continuous", false));
        m.add(0, 2, 1, "Pitido").setCheckable(true).setChecked(prefs.getBoolean("sound", true));
        m.add(0, 3, 2, "Vibración").setCheckable(true).setChecked(prefs.getBoolean("vibrate", true));
        m.add(0, 4, 3, "Gatillo con botones de volumen").setCheckable(true).setChecked(prefs.getBoolean("volumeTrigger", true));
        m.add(0, 5, 4, "Cómo conectar con el PC");
        m.add(0, 6, 5, "Borrar historial");
        m.add(0, 7, 6, "Buscar actualización");
        m.add(0, 8, 7, "Apagar escáner");
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() { @Override public boolean onMenuItemClick(MenuItem i) {
            switch (i.getItemId()) {
                case 1: toggleContinuous(); break;
                case 2: flip("sound", true); break;
                case 3: flip("vibrate", true); break;
                case 4: flip("volumeTrigger", true); break;
                case 5: showHelp(); break;
                case 6: items.clear(); renderHistory(); break;
                case 7: updater.check(true); break;
                case 8: shutdown(true); break;
                default: return false;
            }
            return true;
        } });
        pm.show();
    }
    private void flip(String key, boolean def) { prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply(); }

    private void showHelp() {
        String name = null;
        try { BluetoothAdapter ad = ble.adapter(); name = ad == null ? null : ad.getName(); } catch (SecurityException ignored) {}
        new AlertDialog.Builder(this)
            .setTitle("Conectar con el PC")
            .setMessage("1. En el PC, abre la web con el userscript BT Scanner instalado (Chrome o Edge, con Bluetooth encendido).\n\n"
                + "2. Pulsa la pastilla \"Escáner\" de abajo a la derecha. Se abre una ventanita: pulsa \"Conectar móvil\".\n\n"
                + "3. Elige " + (name == null ? "este móvil" : "\"" + name + "\"") + " en la lista de Chrome y pulsa Emparejar.\n\n"
                + "4. Cuando aquí salga \"Conectado\" en verde, cada lectura se busca sola en el PC. Deja la ventanita abierta (puedes minimizarla).\n\n"
                + "Gatillo: mantén pulsado SCAN (o un botón de volumen) y apunta. Un toque corto escanea hasta 6 s.\n\n"
                + "Versión " + version())
            .setPositiveButton("Entendido", null).show();
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }
}
