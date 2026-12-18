package com.flavio26.btscanner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Mantiene vivo el servidor Bluetooth aunque la pantalla se apague o cambies de app. */
public final class ScanService extends Service implements BleServer.Listener {
    static final String ACTION_STOP = "com.flavio26.btscanner.STOP";
    private static final String CHANNEL = "scanner";
    private static final int ID = 42;
    private BleServer ble;
    private boolean foreground;

    private final BroadcastReceiver btState = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (s == BluetoothAdapter.STATE_ON) ble.start();
            else if (s == BluetoothAdapter.STATE_TURNING_OFF || s == BluetoothAdapter.STATE_OFF) ble.stop();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        ble = BleServer.get(this);
        ble.addListener(this);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Escáner activo", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btState, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(btState, f);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            ble.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(ID, build());
            foreground = true;
        } catch (RuntimeException e) {
            foreground = false; // sin primer plano el servidor sigue mientras la app esté abierta
        }
        ble.start();
        return START_NOT_STICKY;
    }

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pOpen = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent pStop = PendingIntent.getService(this, 2, new Intent(this, ScanService.class).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = ble == null ? "" : ble.detail();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(ble != null && ble.state() == BleServer.CONNECTED ? "BT Scanner · conectado" : "BT Scanner · activo")
            .setContentText(text.length() > 0 ? text : "Esperando al PC…")
            .setContentIntent(pOpen).setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Apagar", pStop).build())
            .build();
    }

    @Override public void onBleState() {
        if (!foreground) return;
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(ID, build()); } catch (RuntimeException ignored) {}
    }
    @Override public void onCommand(String[] fields) {}

    @Override public void onDestroy() {
        ble.removeListener(this);
        try { unregisterReceiver(btState); } catch (RuntimeException ignored) {}
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
