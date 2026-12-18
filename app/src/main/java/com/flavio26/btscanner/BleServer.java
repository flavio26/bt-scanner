package com.flavio26.btscanner;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Servidor GATT del móvil. Anuncia el servicio BT Scanner; el navegador del PC (Web Bluetooth)
 * se conecta, se suscribe a SCAN y recibe cada lectura. El PC responde por CMD (confirmaciones).
 * Todo el estado se toca en el hilo principal.
 */
final class BleServer {
    interface Listener {
        void onBleState();
        void onCommand(String[] fields);
    }

    static final int OFF = 0, NO_PERMISSION = 1, STARTING = 2, WAITING = 3, CONNECTED = 4, ERROR = 5;
    private static BleServer instance;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    static synchronized BleServer get(Context c) {
        if (instance == null) instance = new BleServer(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<Listener>();
    private final Map<String, BluetoothDevice> connected = new HashMap<String, BluetoothDevice>();
    private final Set<String> subscribed = new HashSet<String>();
    private final Map<String, Integer> mtus = new HashMap<String, Integer>();
    private final Map<String, Protocol.Assembler> assemblers = new HashMap<String, Protocol.Assembler>();
    private final Map<String, ByteArrayOutputStream> prepared = new HashMap<String, ByteArrayOutputStream>();
    private final ArrayDeque<Object[]> queue = new ArrayDeque<Object[]>();
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothGattCharacteristic scanChar;
    private boolean advertising, sending, triedWithoutName;
    private byte[] lastValue = new byte[0];
    private int state = OFF;
    private String detail = "";
    private String page = "";
    private String version = "";
    private int sendSerial;

    private BleServer(Context app) { this.app = app; }

    void setVersion(String v) { version = v; }
    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }
    int state() { return state; }
    String detail() { return detail; }
    String page() { return page; }
    int subscribers() { return subscribed.size(); }
    boolean running() { return server != null; }

    private void setState(int s, String d) {
        state = s; detail = d == null ? "" : d;
        for (Listener l : new ArrayList<Listener>(listeners)) l.onBleState();
    }
    private void refresh() {
        if (server == null) return;
        if (!subscribed.isEmpty()) setState(CONNECTED, page.length() > 0 ? page : "PC conectado");
        else if (!connected.isEmpty()) setState(STARTING, "PC conectando…");
        else setState(WAITING, advertising ? "Esperando al PC…" : "Preparando Bluetooth…");
    }

    BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    /** Arranca (o rearranca) servidor + anuncio. Llamar con permisos ya concedidos. */
    synchronized void start() {
        if (server != null) { refresh(); return; }
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (ad == null) { setState(ERROR, "Este móvil no tiene Bluetooth"); return; }
            if (!ad.isEnabled()) { setState(OFF, "Bluetooth apagado"); return; }
            if (!ad.isMultipleAdvertisementSupported() || ad.getBluetoothLeAdvertiser() == null) {
                setState(ERROR, "Este móvil no puede anunciarse por Bluetooth LE"); return;
            }
            setState(STARTING, "Preparando Bluetooth…");
            server = bm.openGattServer(app, callback);
            if (server == null) { setState(ERROR, "No se pudo abrir el servidor Bluetooth"); return; }
            BluetoothGattService svc = new BluetoothGattService(Protocol.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            scanChar = new BluetoothGattCharacteristic(Protocol.SCAN_CHAR,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ);
            BluetoothGattDescriptor cccd = new BluetoothGattDescriptor(Protocol.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE);
            scanChar.addDescriptor(cccd);
            BluetoothGattCharacteristic cmd = new BluetoothGattCharacteristic(Protocol.CMD_CHAR,
                BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE);
            svc.addCharacteristic(scanChar);
            svc.addCharacteristic(cmd);
            advertiser = ad.getBluetoothLeAdvertiser();
            if (!server.addService(svc)) { stop(); setState(ERROR, "No se pudo registrar el servicio"); }
            // el anuncio empieza en onServiceAdded
        } catch (SecurityException e) {
            closeQuietly();
            setState(NO_PERMISSION, "Falta permiso de Bluetooth");
        } catch (RuntimeException e) {
            closeQuietly();
            setState(ERROR, "Error Bluetooth: " + e.getMessage());
        }
    }

    synchronized void stop() {
        closeQuietly();
        setState(OFF, "Apagado");
    }

    private void closeQuietly() {
        try { if (advertiser != null && advertising) advertiser.stopAdvertising(advCallback); } catch (RuntimeException ignored) {}
        try {
            if (server != null) {
                for (BluetoothDevice d : connected.values()) { try { server.cancelConnection(d); } catch (RuntimeException ignored) {} }
                server.close();
            }
        } catch (RuntimeException ignored) {}
        server = null; advertising = false; sending = false; triedWithoutName = false;
        connected.clear(); subscribed.clear(); mtus.clear(); assemblers.clear(); prepared.clear(); queue.clear();
        page = "";
    }

    private void startAdvertising() {
        if (advertiser == null || server == null) return;
        try {
            AdvertiseSettings s = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true).setTimeout(0).build();
            AdvertiseData data = new AdvertiseData.Builder().setIncludeDeviceName(false)
                .addServiceUuid(new ParcelUuid(Protocol.SERVICE)).build();
            String name = null;
            try { BluetoothAdapter ad = adapter(); name = ad == null ? null : ad.getName(); } catch (SecurityException ignored) {}
            boolean withName = !triedWithoutName && name != null && name.getBytes(UTF8).length <= 26;
            AdvertiseData resp = new AdvertiseData.Builder().setIncludeDeviceName(withName).build();
            advertiser.startAdvertising(s, data, resp, advCallback);
        } catch (SecurityException e) {
            setState(NO_PERMISSION, "Falta permiso para anunciarse");
        } catch (RuntimeException e) {
            setState(ERROR, "No se pudo anunciar: " + e.getMessage());
        }
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            ui.post(new Runnable() { @Override public void run() { advertising = true; refresh(); } });
        }
        @Override public void onStartFailure(final int errorCode) {
            ui.post(new Runnable() { @Override public void run() {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) { advertising = true; refresh(); return; }
                if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && !triedWithoutName) { triedWithoutName = true; startAdvertising(); return; }
                advertising = false;
                setState(ERROR, errorCode == ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ? "Bluetooth ocupado por otras apps (reinicia el Bluetooth)" : "Fallo al anunciarse (código " + errorCode + ")");
            } });
        }
    };

    /** Envía un mensaje a todos los PCs suscritos. Devuelve false si no hay ninguno. */
    boolean send(String msg) {
        if (server == null || subscribed.isEmpty()) return false;
        for (String addr : subscribed) {
            BluetoothDevice d = connected.get(addr);
            if (d == null) continue;
            Integer m = mtus.get(addr);
            for (byte[] c : Protocol.chunk(msg, m == null ? 23 : m)) queue.add(new Object[] {d, c});
        }
        lastValue = msg.getBytes(UTF8);
        pump();
        return true;
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (sending || server == null) return;
        Object[] next = queue.peek();
        if (next == null) return;
        BluetoothDevice d = (BluetoothDevice) next[0];
        byte[] data = (byte[]) next[1];
        if (!connected.containsKey(d.getAddress())) { queue.poll(); pump(); return; }
        boolean ok;
        try {
            if (Build.VERSION.SDK_INT >= 33) ok = server.notifyCharacteristicChanged(d, scanChar, false, data) == 0;
            else { scanChar.setValue(data); ok = server.notifyCharacteristicChanged(d, scanChar, false); }
        } catch (RuntimeException e) { ok = false; }
        if (!ok) { // la pila está ocupada: reintentar en un momento
            ui.postDelayed(new Runnable() { @Override public void run() { pump(); } }, 30);
            return;
        }
        sending = true;
        final int serial = ++sendSerial;
        ui.postDelayed(new Runnable() { @Override public void run() { // por si onNotificationSent no llega
            if (sending && serial == sendSerial) { sending = false; queue.poll(); pump(); }
        } }, 600);
    }

    private void handleLines(String addr, byte[] value) {
        Protocol.Assembler a = assemblers.get(addr);
        if (a == null) { a = new Protocol.Assembler(); assemblers.put(addr, a); }
        for (String line : a.feed(value)) {
            String[] f = Protocol.parse(line);
            if (f.length >= 2 && "P".equals(f[0])) { page = f[1]; refresh(); }
            for (Listener l : new ArrayList<Listener>(listeners)) l.onCommand(f);
        }
    }

    private void respond(BluetoothDevice d, int requestId, int status, int offset, byte[] value) {
        try { if (server != null) server.sendResponse(d, requestId, status, offset, value); } catch (RuntimeException ignored) {}
    }

    private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int status, BluetoothGattService service) {
            ui.post(new Runnable() { @Override public void run() { startAdvertising(); } });
        }

        @Override public void onConnectionStateChange(final BluetoothDevice device, int status, final int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // mantiene el enlace abierto en algunos móviles que si no lo cortan a los pocos segundos
                try { if (server != null) server.connect(device, false); } catch (RuntimeException ignored) {}
            }
            ui.post(new Runnable() { @Override public void run() {
                String a = device.getAddress();
                if (newState == BluetoothProfile.STATE_CONNECTED) connected.put(a, device);
                else { connected.remove(a); subscribed.remove(a); mtus.remove(a); assemblers.remove(a); prepared.remove(a); if (subscribed.isEmpty()) page = ""; }
                refresh();
            } });
        }

        @Override public void onMtuChanged(final BluetoothDevice device, final int mtu) {
            ui.post(new Runnable() { @Override public void run() { mtus.put(device.getAddress(), mtu); } });
        }

        @Override public void onNotificationSent(BluetoothDevice device, int status) {
            ui.post(new Runnable() { @Override public void run() { sending = false; sendSerial++; queue.poll(); pump(); } });
        }

        @Override public void onCharacteristicReadRequest(BluetoothDevice device, int requestId, int offset, BluetoothGattCharacteristic c) {
            byte[] v = lastValue;
            if (offset > v.length) { respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); return; }
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, Arrays.copyOfRange(v, offset, v.length));
        }

        @Override public void onDescriptorReadRequest(BluetoothDevice device, int requestId, int offset, BluetoothGattDescriptor d) {
            byte[] v = subscribed.contains(device.getAddress()) ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, v);
        }

        @Override public void onDescriptorWriteRequest(final BluetoothDevice device, int requestId, BluetoothGattDescriptor d,
                                                       boolean preparedWrite, boolean responseNeeded, int offset, final byte[] value) {
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
            if (!Protocol.CCCD.equals(d.getUuid())) return;
            ui.post(new Runnable() { @Override public void run() {
                String a = device.getAddress();
                boolean on = value != null && value.length > 0 && (value[0] & 1) != 0;
                if (on) {
                    connected.put(a, device);
                    subscribed.add(a);
                    send(Protocol.helloMsg(version, Build.MANUFACTURER + " " + Build.MODEL));
                } else subscribed.remove(a);
                refresh();
            } });
        }

        @Override public void onCharacteristicWriteRequest(final BluetoothDevice device, int requestId, BluetoothGattCharacteristic c,
                                                           final boolean preparedWrite, boolean responseNeeded, final int offset, final byte[] value) {
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
            if (!Protocol.CMD_CHAR.equals(c.getUuid())) return;
            ui.post(new Runnable() { @Override public void run() {
                String a = device.getAddress();
                if (preparedWrite) {
                    ByteArrayOutputStream b = prepared.get(a);
                    if (b == null) { b = new ByteArrayOutputStream(); prepared.put(a, b); }
                    if (value != null && b.size() < 8192) b.write(value, 0, value.length);
                } else handleLines(a, value);
            } });
        }

        @Override public void onExecuteWrite(final BluetoothDevice device, int requestId, final boolean execute) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            ui.post(new Runnable() { @Override public void run() {
                ByteArrayOutputStream b = prepared.remove(device.getAddress());
                if (execute && b != null) handleLines(device.getAddress(), b.toByteArray());
            } });
        }
    };
}
