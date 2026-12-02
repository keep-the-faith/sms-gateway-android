package pro.ktf.smsgateway.sms

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** Required for the default SMS app role ("respond via message" on incoming calls). Does nothing. */
class RespondViaMessageService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
