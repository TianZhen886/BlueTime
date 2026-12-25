package app.bluetime;

import android.Manifest;
import android.app.Application;
import android.app.NotificationManager;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.widget.Toast;
import org.json.*;
import java.util.*;

public class BlueTime extends Application {
    final Handler main = new Handler(Looper.getMainLooper());
    private Store db;
    private SharedPreferences prefs;
    BluetoothAdapter adapter;
    volatile Recorder recorder;
    private final Map<String, String> active = new LinkedHashMap<>();
    private final Set<String> playing = new HashSet<>();
    private String choice;

    @Override public void onCreate() {
        super.onCreate();
        db = new Store(this);
        db.recover();
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        choice = prefs.getString("selected", "");
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
    }

    boolean allowed() {
        return Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    boolean auto() { return prefs.getBoolean("auto", true); }

    void setAuto(boolean enabled) {
        prefs.edit().putBoolean("auto",enabled).apply();
    }

    boolean firstPermissionPrompt() {
        if (prefs.getBoolean("asked",false)) return false;
        prefs.edit().putBoolean("asked",true).apply();
        return true;
    }

    // All callers run on the main thread. A wake-up is idempotent, including
    // when Android sends both the link event and the audio-profile event.
    void ensureRecorder(String source) {
        if (!auto() || !allowed() || adapter == null) return;
        if (recorder != null) {
            recorder.refresh();
            return;
        }
        try {
            startForegroundService(new Intent(this,Recorder.class));
            android.util.Log.i("BlueTime","Automatic start requested from " + source);
        } catch (IllegalStateException | SecurityException e) {
            // Some OEMs block background launches. Retry at the next system event or onResume.
            android.util.Log.w("BlueTime","Automatic start unavailable from " + source);
            if ("activity".equals(source)) tell("后台服务受到限制，请检查应用设置");
        }
    }

    void tell(String message) {
        main.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private static String label(BluetoothDevice device) {
        String n = device.getName();
        return n == null || n.trim().isEmpty() ? "蓝牙耳机" : n;
    }

    synchronized void sample(BluetoothA2dp proxy) {
        Map<String, String> next = new LinkedHashMap<>();
        Set<String> audible = new HashSet<>();
        if (proxy != null) {
            for (BluetoothDevice device : proxy.getConnectedDevices()) {
                String id = device.getAddress();
                next.put(id, label(device));
                if (proxy.isA2dpPlaying(device)) audible.add(id);
            }
        }
        long now = System.currentTimeMillis();
        for (String id : active.keySet()) {
            if (!next.containsKey(id)) db.update(id, active.get(id), false, false, now);
        }
        for (String id : next.keySet()) db.update(id, next.get(id), true, audible.contains(id), now);
        if (!active.keySet().equals(next.keySet()) || !playing.equals(audible))
            android.util.Log.i("BlueTime","Saved audio state: connected=" + next.size()
                + " playing=" + audible.size());
        active.clear(); active.putAll(next);
        playing.clear(); playing.addAll(audible);
    }

    synchronized void end() {
        db.stopAll(System.currentTimeMillis());
        active.clear(); playing.clear();
    }

    synchronized String status() {
        if (active.isEmpty()) return "等待蓝牙音频设备连接";
        return "已连接 " + active.size() + " 台设备 · " + playing.size() + " 台正在传输音频";
    }

    private Map<String,String> devices() throws JSONException {
        Map<String,String> all = new LinkedHashMap<>(active);
        JSONArray known = db.known();
        for (int i=0; i<known.length(); i++) {
            JSONObject d = known.getJSONObject(i);
            all.putIfAbsent(d.getString("id"), d.getString("name"));
        }
        if (allowed() && adapter != null && adapter.isEnabled()) {
            try {
                for (BluetoothDevice d : adapter.getBondedDevices()) {
                    BluetoothClass type = d.getBluetoothClass();
                    if (type != null && type.getMajorDeviceClass() == BluetoothClass.Device.Major.AUDIO_VIDEO)
                        all.putIfAbsent(d.getAddress(), label(d));
                }
            } catch (SecurityException ignored) { /* permission changed while enumerating */ }
        }
        return all;
    }

    synchronized JSONObject state() throws JSONException {
        Map<String,String> all = devices();
        JSONArray list = new JSONArray();
        for (String id : all.keySet()) {
            list.put(new JSONObject().put("id", id).put("name", all.get(id))
                .put("connected", active.containsKey(id)).put("playing", playing.contains(id)));
        }
        String id = selected(all);
        return db.snapshot(id, System.currentTimeMillis())
            .put("devices", list).put("id", id).put("name", all.getOrDefault(id,""))
            .put("auto",auto()).put("running", recorder != null).put("connected", active.containsKey(id))
            .put("playing", playing.contains(id)).put("permission", allowed())
            .put("bluetooth", adapter != null && adapter.isEnabled())
            .put("notifications", getSystemService(NotificationManager.class).areNotificationsEnabled());
    }

    private String selected(Map<String,String> all) {
        return all.containsKey(choice) ? choice : all.isEmpty() ? "" : all.keySet().iterator().next();
    }

    synchronized void select(String id) throws JSONException {
        if (!devices().containsKey(id)) return;
        choice = id;
        prefs.edit().putString("selected", id).apply();
    }

    synchronized void save(JSONObject input) throws JSONException {
        Map<String,String> all = devices();
        String id = selected(all);
        if (id.isEmpty() || !id.equals(input.optString("id",id)))
            throw new IllegalArgumentException("设备已变化，请重新选择");
        if (!active.containsKey(id))
            db.update(id, all.get(id), false, false, System.currentTimeMillis());
        db.save(id, input.getDouble("price"), input.optString("date",""), input.getDouble("initialHours"));
        select(id);
    }

    synchronized int importData(String id, JSONObject input) throws JSONException {
        Map<String,String> all = devices();
        if (id.isEmpty() || !id.equals(selected(all))) throw new IllegalArgumentException("请重新选择耳机");
        if (!active.containsKey(id))
            db.update(id, all.get(id), false, false, System.currentTimeMillis());
        return db.importSessions(id, all.get(id), input);
    }
}
