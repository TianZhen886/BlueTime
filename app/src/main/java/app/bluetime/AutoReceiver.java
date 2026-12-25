package app.bluetime;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Wake on system events. Never infer a timed session from broadcast extras. */
public final class AutoReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        BlueTime app = (BlueTime)context.getApplicationContext();
        if (!app.auto() || !app.allowed()) return;
        String action = intent.getAction();
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
            app.ensureRecorder("acl");
        } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
            if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE,-1) == BluetoothProfile.STATE_CONNECTED)
                app.ensureRecorder("a2dp");
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            app.ensureRecorder("boot");
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            app.ensureRecorder("upgrade");
        }
    }
}
