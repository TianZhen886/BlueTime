package app.bluetime;

import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import android.util.Log;

public final class Recorder extends Service implements BluetoothProfile.ServiceListener {
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION = 11;
    private BlueTime app;
    private BluetoothA2dp a2dp;
    private NotificationManager manager;
    private boolean registered, waiting, destroyed;
    private String message;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::refresh;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            // Treat broadcasts only as refresh requests. Read state from the system proxy.
            refresh();
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, 600);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        app = (BlueTime)getApplication();
        manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"蓝牙计时",NotificationManager.IMPORTANCE_LOW));
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this,1,new Intent(this,Recorder.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.notify).setContentTitle("BlueTime · 自动记录已开启")
            .setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(false).addAction(new Notification.Action.Builder(null,"关闭自动记录",stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) app.setAuto(false);
        if (!app.auto() || !app.allowed() || app.adapter == null) {
            stopSelf(); return START_NOT_STICKY;
        }
        try {
            message = app.status();
            startForeground(NOTIFICATION, notification(message));
            app.recorder = this;
            if (!registered) {
                IntentFilter filter = new IntentFilter();
                filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
                filter.addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED);
                filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
                filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver,filter,RECEIVER_EXPORTED);
                else registerReceiver(receiver,filter);
                registered = true;
            }
            refresh();
            return START_STICKY;
        } catch (RuntimeException e) {
            Log.e("BlueTime","Unable to start recording",e);
            app.tell("无法启动蓝牙计时，请检查附近设备权限和后台限制");
            stopSelf(); return START_NOT_STICKY;
        }
    }

    @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
        if (destroyed) { app.adapter.closeProfileProxy(profile,proxy); return; }
        waiting = false;
        a2dp = (BluetoothA2dp) proxy;
        refresh();
    }

    @Override public void onServiceDisconnected(int profile) {
        if (destroyed) return;
        // The adapter owns this profile listener and reconnects it after Bluetooth restarts.
        if (a2dp != null) app.sample(null);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 800);
    }

    void refresh() {
        if (destroyed) return;
        handler.removeCallbacks(tick);
        try {
            if (!app.auto() || !app.allowed()) { stopSelf(); return; }
            boolean enabled = app.adapter.isEnabled();
            if (!enabled && a2dp != null) {
                BluetoothA2dp previous = a2dp;
                a2dp = null;
                app.adapter.closeProfileProxy(BluetoothProfile.A2DP,previous);
            }
            if (enabled && a2dp == null && !waiting)
                waiting = app.adapter.getProfileProxy(this,this,BluetoothProfile.A2DP);
            app.sample(enabled ? a2dp : null);
            String current = enabled ? app.status() : "蓝牙已关闭，等待开启";
            if (!current.equals(message)) {
                message = current;
                manager.notify(NOTIFICATION, notification(message));
            }
            // Broadcasts handle reconnects. Do not wake or poll the radio when it is off.
            if (enabled) handler.postDelayed(tick, a2dp == null ? 5000 : 30000);
        } catch (SecurityException e) {
            app.tell("附近设备权限不可用，已停止记录");
            stopSelf();
        } catch (RuntimeException e) {
            Log.e("BlueTime","Bluetooth refresh failed",e);
            app.tell("蓝牙状态读取失败，已停止记录");
            stopSelf();
        }
    }

    @Override public void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (registered) unregisterReceiver(receiver);
        if (a2dp != null) app.adapter.closeProfileProxy(BluetoothProfile.A2DP,a2dp);
        if (app.recorder == this) {
            app.recorder = null;
            app.end();
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
