// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.relay;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelUuid;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.UUID;

/**
 * MuseDive Relay: this phone only forwards BLE setup packets between the Muse app (over
 * Bluetooth) and MuseDive on the owner's phone (over the local network), using the same
 * MD01 framing as the Mac relay. It holds no account, no keys and no session data; the
 * pairing payload stays encrypted end to end between Muse and MuseDive.
 */
@SuppressLint("MissingPermission")
public class MainActivity extends Activity {
    private static final UUID SERVICE = UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c");
    private static final UUID RX = UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01");
    private static final UUID TX = UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int PORT = 47653;
    private static final String RELAY_NAME = "MG-relay";

    private EditText addressField;
    private EditText codeField;
    private Button startButton;
    private TextView status;

    private final Object lock = new Object();
    private Socket socket;
    private DataOutputStream toPhone;
    private BluetoothGattServer server;
    private BluetoothGattCharacteristic tx;
    private BluetoothDevice central;
    private int mtu = 23;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private boolean sending;
    private final ByteArrayOutputStream prepared = new ByteArrayOutputStream();
    private String originalName;
    private volatile boolean running;
    private volatile Integer result;

    private final AdvertiseCallback advertising = new AdvertiseCallback() {
        @Override public void onStartFailure(int errorCode) {
            setStatus("Siaran Bluetooth gagal (" + errorCode + "). Nyalakan Bluetooth lalu coba lagi.");
            stopAll();
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("MuseDive Relay");
        title.setTextSize(26);
        root.addView(title);

        TextView body = new TextView(this);
        body.setText("HP ini hanya meneruskan paket Bluetooth untuk pairing MuseDive di HP utama. "
                + "Tanpa login, tanpa kunci. Kedua HP harus dalam Wi-Fi yang sama (atau hotspot HP utama). "
                + "Masukkan alamat dan kode yang tampil di MuseDive HP utama.");
        body.setPadding(0, pad / 2, 0, pad);
        root.addView(body);

        addressField = new EditText(this);
        addressField.setHint("Alamat HP utama (contoh 192.168.1.5)");
        addressField.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(addressField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        codeField = new EditText(this);
        codeField.setHint("Kode 6 digit");
        codeField.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(codeField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        startButton = new Button(this);
        startButton.setText("Mulai relay");
        startButton.setOnClickListener(v -> start());
        root.addView(startButton);

        status = new TextView(this);
        status.setPadding(0, pad, 0, 0);
        root.addView(status);

        setContentView(root);
    }

    @Override protected void onDestroy() {
        stopAll();
        super.onDestroy();
    }

    private void setStatus(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private void start() {
        if (running) { stopAll(); setStatus("Relay berhenti."); return; }
        if (Build.VERSION.SDK_INT >= 31) {
            boolean advertise = checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
            boolean connect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
            if (!advertise || !connect) {
                requestPermissions(new String[]{
                        Manifest.permission.BLUETOOTH_ADVERTISE,
                        Manifest.permission.BLUETOOTH_CONNECT}, 1);
                setStatus("Izinkan Perangkat di sekitar, lalu ketuk Mulai relay lagi.");
                return;
            }
        }
        String address = addressField.getText().toString().trim();
        String code = codeField.getText().toString().trim();
        if (address.isEmpty() || code.length() != 6) {
            setStatus("Isi alamat HP utama dan kode 6 digit dari MuseDive.");
            return;
        }
        running = true;
        result = null;
        startButton.setText("Berhenti");
        setStatus("Menyambung ke HP utama…");
        new Thread(() -> connect(address, code), "relay-connect").start();
    }

    private void connect(String address, String code) {
        try {
            Socket candidate = new Socket();
            candidate.connect(new InetSocketAddress(address, PORT), 10_000);
            candidate.setSoTimeout(180_000);
            DataOutputStream out = new DataOutputStream(candidate.getOutputStream());
            DataInputStream in = new DataInputStream(candidate.getInputStream());
            out.write(("MDR1" + code).getBytes(StandardCharsets.US_ASCII));
            out.flush();
            byte[] reply = new byte[3];
            in.readFully(reply);
            if (!"OK\n".equals(new String(reply, StandardCharsets.US_ASCII))) {
                candidate.close();
                fail("Kode ditolak HP utama. Periksa kode di MuseDive, lalu coba lagi.");
                return;
            }
            int magic = in.readInt();
            if (magic != 0x4d443031) {
                candidate.close();
                fail("HP utama bukan MuseDive mode relay.");
                return;
            }
            synchronized (lock) {
                socket = candidate;
                toPhone = out;
            }
            if (!startBluetooth()) return;
            sendWord(0);
            setStatus("Relay menyiarkan Bluetooth sebagai MG-relay. Di HP utama, buka Muse → "
                    + "Perangkat → + lalu tambahkan MG-relay.");
            readFromPhone(in);
        } catch (IOException e) {
            if (running) fail("Tidak bisa menyambung ke HP utama. Periksa Wi-Fi yang sama dan alamatnya.");
        }
    }

    private void readFromPhone(DataInputStream in) throws IOException {
        while (running) {
            int size = in.readUnsignedShort();
            if (size == 0 || size == 65535) {
                result = size;
                drainThenFinish();
                return;
            }
            if (size > 160) throw new IOException("packet");
            byte[] packet = new byte[size];
            in.readFully(packet);
            synchronized (lock) {
                if (queue.size() > 512) throw new IOException("queue");
                queue.add(packet);
            }
            pump();
        }
    }

    private boolean startBluetooth() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        BluetoothLeAdvertiser advertiser = adapter == null ? null : adapter.getBluetoothLeAdvertiser();
        if (adapter == null || !adapter.isEnabled() || advertiser == null) {
            fail("Bluetooth mati atau tidak mendukung siaran. Nyalakan Bluetooth lalu coba lagi.");
            return false;
        }
        // The Muse scanner may look for an MG- name; Android only advertises the adapter
        // name, so borrow it for the session and give it back afterwards.
        originalName = adapter.getName();
        try { adapter.setName(RELAY_NAME); } catch (SecurityException ignored) { }
        BluetoothGattServer gatt = manager.openGattServer(this, callback);
        if (gatt == null) {
            fail("Server Bluetooth tidak bisa dibuka.");
            return false;
        }
        server = gatt;
        BluetoothGattService service = new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        BluetoothGattCharacteristic rx = new BluetoothGattCharacteristic(RX,
                BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE);
        tx = new BluetoothGattCharacteristic(TX,
                BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ);
        tx.addDescriptor(new BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE));
        service.addCharacteristic(rx);
        service.addCharacteristic(tx);
        gatt.addService(service);
        advertise(advertiser);
        return true;
    }

    private void advertise(BluetoothLeAdvertiser advertiser) {
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build();
        AdvertiseData response = new AdvertiseData.Builder().setIncludeDeviceName(true).build();
        advertiser.startAdvertising(settings, data, response, advertising);
    }

    private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
        @Override public void onConnectionStateChange(BluetoothDevice device, int statusCode, int newState) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                synchronized (lock) { central = device; }
                setStatus("Aplikasi Muse terhubung. Setujui pairing di HP utama…");
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                synchronized (lock) {
                    central = null;
                    queue.clear();
                    sending = false;
                }
                if (result == null && running) {
                    sendWord(0);
                    BluetoothManager manager = getSystemService(BluetoothManager.class);
                    BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                    if (adapter != null && adapter.getBluetoothLeAdvertiser() != null) {
                        advertise(adapter.getBluetoothLeAdvertiser());
                    }
                    setStatus("Muse terputus. Relay menyiarkan lagi, tambahkan MG-relay di HP utama.");
                }
            }
        }

        @Override public void onMtuChanged(BluetoothDevice device, int newMtu) {
            synchronized (lock) { mtu = Math.min(newMtu, 185); }
        }

        @Override public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                BluetoothGattCharacteristic characteristic, boolean preparedWrite,
                boolean responseNeeded, int offset, byte[] value) {
            byte[] bytes = value == null ? new byte[0] : value;
            if (preparedWrite) {
                synchronized (lock) { prepared.write(bytes, 0, bytes.length); }
            } else {
                forward(bytes);
            }
            if (responseNeeded && server != null) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, bytes);
            }
        }

        @Override public void onExecuteWrite(BluetoothDevice device, int requestId, boolean execute) {
            byte[] whole;
            synchronized (lock) {
                whole = prepared.toByteArray();
                prepared.reset();
            }
            if (execute && whole.length > 0) forward(whole);
            if (server != null) server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
        }

        @Override public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                BluetoothGattDescriptor descriptor, boolean preparedWrite,
                boolean responseNeeded, int offset, byte[] value) {
            if (responseNeeded && server != null) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
            }
        }

        @Override public void onCharacteristicReadRequest(BluetoothDevice device, int requestId,
                int offset, BluetoothGattCharacteristic characteristic) {
            if (server != null) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, new byte[0]);
            }
        }

        @Override public void onNotificationSent(BluetoothDevice device, int statusCode) {
            synchronized (lock) { sending = false; }
            pump();
            drainThenFinish();
        }
    };

    private void forward(byte[] write) {
        if (write.length == 0 || write.length > 8192) return;
        int limit;
        synchronized (lock) { limit = Math.min(160, Math.max(20, mtu - 3)); }
        try {
            synchronized (lock) {
                if (toPhone == null) return;
                toPhone.writeShort(write.length);
                toPhone.writeShort(limit);
                toPhone.write(write);
                toPhone.flush();
            }
        } catch (IOException e) {
            fail("Sambungan ke HP utama putus.");
        }
    }

    private void sendWord(int value) {
        try {
            synchronized (lock) {
                if (toPhone == null) return;
                toPhone.writeShort(value);
                toPhone.flush();
            }
        } catch (IOException ignored) { }
    }

    private void pump() {
        BluetoothDevice device;
        byte[] packet;
        synchronized (lock) {
            if (sending || central == null || tx == null) return;
            packet = queue.poll();
            if (packet == null) return;
            sending = true;
            device = central;
        }
        boolean queued;
        if (Build.VERSION.SDK_INT >= 33) {
            queued = server != null
                    && server.notifyCharacteristicChanged(device, tx, false, packet)
                    == android.bluetooth.BluetoothStatusCodes.SUCCESS;
        } else {
            tx.setValue(packet);
            queued = server != null && server.notifyCharacteristicChanged(device, tx, false);
        }
        if (!queued) synchronized (lock) { sending = false; }
    }

    private void drainThenFinish() {
        Integer done = result;
        if (done == null) return;
        synchronized (lock) {
            if (sending || !queue.isEmpty()) return;
        }
        new Thread(() -> {
            try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
            setStatus(done == 0
                    ? "Selesai. MuseDive di HP utama sudah terhubung. Relay boleh ditutup dan APK ini boleh dicopot."
                    : "Pairing ditolak atau gagal di HP utama. Coba lagi dari awal.");
            stopAll();
        }, "relay-finish").start();
    }

    private void fail(String message) {
        setStatus(message);
        stopAll();
    }

    private void stopAll() {
        running = false;
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter != null) {
            try {
                if (adapter.getBluetoothLeAdvertiser() != null) {
                    adapter.getBluetoothLeAdvertiser().stopAdvertising(advertising);
                }
            } catch (Exception ignored) { }
            if (originalName != null) {
                try { adapter.setName(originalName); } catch (Exception ignored) { }
                originalName = null;
            }
        }
        synchronized (lock) {
            queue.clear();
            sending = false;
            central = null;
            toPhone = null;
        }
        if (server != null) {
            try { server.close(); } catch (Exception ignored) { }
            server = null;
        }
        Socket open = socket;
        socket = null;
        if (open != null) {
            try { open.close(); } catch (IOException ignored) { }
        }
        runOnUiThread(() -> startButton.setText("Mulai relay"));
    }
}
