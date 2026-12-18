// SPDX-License-Identifier: GPL-3.0-or-later
package ru.toxblh.otsvet;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the service at boot and after an update, when the person made the phone available to computers. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (Otsvet.enabled(context)) OtsvetService.start(context);
    }
}
