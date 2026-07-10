package com.infrared.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject

class IrMqttService : Service() {

    companion object {
        private const val TAG = "IrMqttService"
        private const val FOREGROUND_CHANNEL_ID = "ir_mqtt_service"
        private const val FOREGROUND_NOTIF_ID = 2001
        const val ACTION_STATUS = "com.infrared.manager.MQTT_STATUS"
        const val EXTRA_STATUS = "status"
        const val STATUS_CONNECTING = "connecting"
        const val STATUS_CONNECTED = "connected"
        const val STATUS_DISCONNECTED = "disconnected"
        const val STATUS_ERROR = "error"
    }

    private var mqttClient: MqttClient? = null
    private lateinit var irManager: ConsumerIrManager

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(FOREGROUND_NOTIF_ID, buildForegroundNotification())
        irManager = getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        connectMqtt()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            mqttClient?.disconnect()
            mqttClient?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing MQTT client: ${e.message}")
        }
        broadcastStatus(STATUS_DISCONNECTED)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun connectMqtt() {
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val host = prefs.getString("mqtt_host", "").orEmpty().trim()
        val port = prefs.getString("mqtt_port", "1883").orEmpty().trim().ifBlank { "1883" }
        val username = prefs.getString("mqtt_username", "").orEmpty()
        val password = prefs.getString("mqtt_password", "").orEmpty()
        val topic = prefs.getString("mqtt_topic", "").orEmpty().trim()

        if (host.isBlank() || topic.isBlank()) {
            Log.w(TAG, "MQTT broker host or topic not configured")
            broadcastStatus(STATUS_ERROR, "Broker host or topic not set")
            stopSelf()
            return
        }

        broadcastStatus(STATUS_CONNECTING)

        Thread {
            try {
                val serverUri = "tcp://$host:$port"
                val clientId = "irmanager-${Build.MODEL}-${System.currentTimeMillis()}"
                val client = MqttClient(serverUri, clientId, MemoryPersistence())

                val options = MqttConnectOptions().apply {
                    isCleanSession = true
                    isAutomaticReconnect = true
                    connectionTimeout = 15
                    keepAliveInterval = 30
                    if (username.isNotBlank()) {
                        userName = username
                        this.password = password.toCharArray()
                    }
                }

                client.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        Log.i(TAG, "MQTT connected (reconnect=$reconnect) to $serverURI")
                        broadcastStatus(STATUS_CONNECTED)
                        try {
                            client.subscribe(topic, 1)
                            Log.i(TAG, "Subscribed to topic: $topic")
                        } catch (e: Exception) {
                            Log.e(TAG, "Subscribe failed: ${e.message}")
                        }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        Log.w(TAG, "MQTT connection lost: ${cause?.message}")
                        broadcastStatus(STATUS_DISCONNECTED, cause?.message)
                    }

                    override fun messageArrived(topicRecv: String?, message: MqttMessage?) {
                        val payload = message?.toString().orEmpty()
                        Log.i(TAG, "Message on $topicRecv: $payload")
                        handleCommand(payload)
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                })

                client.connect(options)
                mqttClient = client
            } catch (e: Exception) {
                Log.e(TAG, "MQTT connect failed: ${e.message}")
                broadcastStatus(STATUS_ERROR, e.message)
            }
        }.start()
    }

    private fun handleCommand(payload: String) {
        try {
            val json = JSONObject(payload)
            val frequency: Int
            val pattern: IntArray

            if (json.has("pattern")) {
                // Raw IR pattern supplied directly
                frequency = json.optInt("frequency", 38000)
                val arr = json.getJSONArray("pattern")
                pattern = IntArray(arr.length()) { i -> arr.getInt(i) }
            } else if (json.has("code")) {
                // Look up a named code from the saved code library
                val codeName = json.getString("code")
                val codeDef = lookupCode(codeName) ?: run {
                    Log.w(TAG, "Unknown IR code: $codeName")
                    return
                }
                frequency = codeDef.optInt("frequency", 38000)
                val arr = codeDef.getJSONArray("pattern")
                pattern = IntArray(arr.length()) { i -> arr.getInt(i) }
            } else {
                Log.w(TAG, "MQTT payload missing 'code' or 'pattern' field")
                return
            }

            transmit(frequency, pattern)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle MQTT command: ${e.message}")
        }
    }

    private fun lookupCode(name: String): JSONObject? {
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val codesJson = prefs.getString("ir_codes", "{}").orEmpty()
        return try {
            JSONObject(codesJson).optJSONObject(name)
        } catch (e: Exception) {
            null
        }
    }

    private fun transmit(frequency: Int, pattern: IntArray) {
        if (!irManager.hasIrEmitter()) {
            Log.w(TAG, "Device has no IR emitter")
            return
        }
        try {
            irManager.transmit(frequency, pattern)
            Log.i(TAG, "IR transmitted: freq=$frequency, pulses=${pattern.size}")
        } catch (e: Exception) {
            Log.e(TAG, "IR transmit failed: ${e.message}")
        }
    }

    private fun broadcastStatus(status: String, detail: String? = null) {
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        prefs.edit().putString("service_status", status).apply()
        val intent = Intent(ACTION_STATUS).apply {
            putExtra(EXTRA_STATUS, status)
            detail?.let { putExtra("detail", it) }
            setPackage(packageName)
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                FOREGROUND_CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        return NotificationCompat.Builder(this, FOREGROUND_CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_service_text))
            .setSmallIcon(R.drawable.ic_service_notification)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
