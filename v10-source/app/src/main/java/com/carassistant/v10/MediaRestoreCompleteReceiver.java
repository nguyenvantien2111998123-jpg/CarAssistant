package com.carassistant.v10;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Legacy completion broadcast retained for compatibility; the WYN-first flow no longer uses it. */
public final class MediaRestoreCompleteReceiver extends BroadcastReceiver {
    public static final String ACTION =
            "com.carassistant.v10.ACTION_MEDIA_RECOVERY_FINISHED";
    @Override public void onReceive(Context context, Intent intent) {
        if (intent != null && ACTION.equals(intent.getAction())) {
            Log.i("CarAssistantMediaResume",
                    "Ignoring legacy media-complete handoff; WYN now runs before media restore");
        }
    }
}
