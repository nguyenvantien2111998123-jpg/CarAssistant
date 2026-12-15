package com.carassistant.standalone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.AapSession
import net.prototux.aare.aap.PhoneDescription
import net.prototux.aare.aap.SessionOptions
import com.carassistant.standalone.usb.AareUsbAccessoryTransport

/**
 * Explicitly user-started AAP handshake probe. This intentionally opens no service channels:
 * its purpose is to verify AOA stream + AAP version/TLS/auth/service-discovery with the receiver.
 */
class AapHandshakeService : Service() {
    private var session: AapSession? = null
    private var peerKey: String? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        when (intent?.action) {
            ACTION_STOP -> {
                session?.stop()
                setStatus("AAP probe stopped by user.")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> startProbe()
        }
        return START_NOT_STICKY
    }

    private fun startProbe() {
        if (session != null && session?.isClosed == false) {
            setStatus("AAP handshake probe is already running.")
            return
        }
        val usb = getSystemService(USB_SERVICE) as UsbManager
        val accessory: UsbAccessory = usb.accessoryList
            ?.firstOrNull { AareUsbAccessoryTransport.isSupportedAccessory(it) }
            ?: run {
                setStatus("No supported Android Auto AOA accessory is currently exposed.")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
        if (!usb.hasPermission(accessory)) {
            setStatus("USB accessory permission is not granted. Grant USB access, then start the probe again.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val transport = runCatching { AareUsbAccessoryTransport(usb, accessory) }.getOrElse {
            setStatus("USB transport open failed: ${it.message ?: it.javaClass.simpleName}")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val stablePeerKey = "usb:${accessory.manufacturer.orEmpty()}|${accessory.model.orEmpty()}"
        peerKey = stablePeerKey
        val identity = runCatching { AapIdentityStore(this).loadOrCreate() }.getOrElse {
            transport.close()
            setStatus("Local AAP identity could not be created: ${it.message}")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val pins = AapHeadUnitPinStore(this)
        val log = object : AapLog {
            override fun i(msg: String) { appendLog("I $msg") }
            override fun w(msg: String, t: Throwable?) { appendLog("W $msg ${t?.message.orEmpty()}") }
            override fun e(msg: String, t: Throwable?) { appendLog("E $msg ${t?.message.orEmpty()}") }
        }
        val callbacks = object : AapSession.Callbacks {
            override fun onServiceDiscovery(
                session: AapSession,
                response: aap_protobuf.service.control.message.ServiceDiscoveryResponseOuterClass.ServiceDiscoveryResponse,
            ): List<net.prototux.aare.aap.ServiceChannel> {
                val services = response.channelsList.joinToString { "${it.id}" }
                setStatus("AAP TLS and service discovery succeeded. Receiver channels: ${response.channelsCount} [${services}]. No projection channels opened in this probe.")
                appendLog("Service discovery: ${response.channelsCount} channels")
                return emptyList()
            }

            override fun onRunning(session: AapSession) {
                setStatus("AAP control session RUNNING. USB/AAP handshake succeeded; video/audio/input channels are not enabled in this probe.")
            }

            override fun onClosed(session: AapSession, reason: String, error: Throwable?) {
                val refusal = session.pinRefusal
                if (refusal != null) {
                    prefs().edit()
                        .putString(KEY_PENDING_PEER, refusal.peerKey)
                        .putString(KEY_PENDING_FINGERPRINT, refusal.fingerprint)
                        .apply()
                    setStatus("Receiver certificate is not trusted. SHA-256: ${refusal.fingerprint}. Verify the fingerprint before using Trust and retry.")
                } else if (session.certificateRefusal != null) {
                    setStatus("Receiver refused the phone's self-signed TLS identity. This factory head unit may require its own authorized phone certificate; no bypass is attempted.")
                } else {
                    setStatus("AAP session closed: $reason")
                }
                appendLog("Closed: $reason; error=${error?.javaClass?.simpleName}: ${error?.message.orEmpty()}")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        val aap = AapSession(
            transport,
            identity,
            PhoneDescription(Build.MODEL, "CarAsistant Standalone"),
            callbacks,
            log,
            SessionOptions(
                sendPings = false,
                pins = pins,
                peerKey = stablePeerKey,
                trustOnFirstUse = false,
            ),
        )
        session = aap
        setStatus("USB stream opened. Waiting for AAP version/TLS handshake from receiver…")
        appendLog("Probe started: ${transport.name}")
        aap.start()
    }

    override fun onDestroy() {
        session?.takeUnless { it.isClosed }?.stop()
        session = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_usb)
            .setContentTitle("CarAsistant AAP connection")
            .setContentText("Testing USB projection protocol")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Car connection", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun setStatus(value: String) {
        prefs().edit().putString(KEY_STATUS, value).apply()
    }

    private fun appendLog(value: String) {
        val old = prefs().getString(KEY_LOG, "").orEmpty()
        val line = "${System.currentTimeMillis()} | $value"
        val merged = (old + "\n" + line).takeLast(MAX_LOG_CHARS)
        prefs().edit().putString(KEY_LOG, merged).apply()
    }

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val CHANNEL = "carassistant_aap"
        private const val NOTIFICATION_ID = 2301
        private const val ACTION_START = "com.carassistant.standalone.action.AAP_START"
        private const val ACTION_STOP = "com.carassistant.standalone.action.AAP_STOP"
        private const val PREFS = "aap_probe"
        private const val KEY_STATUS = "status"
        private const val KEY_LOG = "log"
        private const val KEY_PENDING_PEER = "pending_peer"
        private const val KEY_PENDING_FINGERPRINT = "pending_fingerprint"
        private const val MAX_LOG_CHARS = 12000

        @JvmStatic fun status(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_STATUS, "AAP probe has not been started.") ?: "AAP probe has not been started."

        @JvmStatic fun start(context: Context) {
            val intent = Intent(context, AapHandshakeService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        @JvmStatic fun stop(context: Context) {
            val intent = Intent(context, AapHandshakeService::class.java).setAction(ACTION_STOP)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        @JvmStatic fun pendingFingerprint(context: Context): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING_FINGERPRINT, null)

        @JvmStatic fun trustPendingAndRestart(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val peer = prefs.getString(KEY_PENDING_PEER, null)
            val fingerprint = prefs.getString(KEY_PENDING_FINGERPRINT, null)
            if (peer.isNullOrBlank() || fingerprint.isNullOrBlank()) {
                prefs.edit().putString(KEY_STATUS, "There is no pending receiver certificate to trust.").apply()
                return
            }
            AapHeadUnitPinStore(context).add(peer, fingerprint)
            prefs.edit().remove(KEY_PENDING_PEER).remove(KEY_PENDING_FINGERPRINT)
                .putString(KEY_STATUS, "Receiver certificate pin saved. Reconnecting to verify it…").apply()
            start(context)
        }
    }
}
