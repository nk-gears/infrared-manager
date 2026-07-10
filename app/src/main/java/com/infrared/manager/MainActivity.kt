package com.infrared.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.infrared.manager.databinding.ActivityMainBinding
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("prefs", MODE_PRIVATE) }
    private val irManager by lazy { getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val status = intent?.getStringExtra(IrMqttService.EXTRA_STATUS) ?: return
            updateStatusUI(status)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.brokerHostInput.setText(prefs.getString("mqtt_host", ""))
        binding.brokerPortInput.setText(prefs.getString("mqtt_port", "1883"))
        binding.brokerUsernameInput.setText(prefs.getString("mqtt_username", ""))
        binding.brokerPasswordInput.setText(prefs.getString("mqtt_password", ""))
        binding.mqttTopicInput.setText(prefs.getString("mqtt_topic", "home/ir/cmd"))
        binding.irCodesInput.setText(prefs.getString("ir_codes", defaultIrCodes()))
        binding.testCommandInput.setText(prefs.getString("last_test_command", ""))

        binding.saveBrokerButton.setOnClickListener { saveBrokerSettings() }
        binding.saveCodesButton.setOnClickListener { saveIrCodes() }
        binding.startServiceButton.setOnClickListener { startMqttService() }
        binding.stopServiceButton.setOnClickListener { stopMqttService() }
        binding.testTransmitButton.setOnClickListener { testTransmit() }

        if (irManager == null || irManager?.hasIrEmitter() != true) {
            binding.hardwareWarning.text = getString(R.string.warning_no_ir_hardware)
            binding.hardwareWarning.visibility = android.view.View.VISIBLE
        } else {
            binding.hardwareWarning.visibility = android.view.View.GONE
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(IrMqttService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(statusReceiver, filter)
        }
        updateStatusUI(prefs.getString("service_status", IrMqttService.STATUS_DISCONNECTED)!!)
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(statusReceiver)
        } catch (e: IllegalArgumentException) {
            // Not registered — ignore
        }
    }

    private fun saveBrokerSettings() {
        val host = binding.brokerHostInput.text.toString().trim()
        val port = binding.brokerPortInput.text.toString().trim().ifBlank { "1883" }
        val username = binding.brokerUsernameInput.text.toString()
        val password = binding.brokerPasswordInput.text.toString()
        val topic = binding.mqttTopicInput.text.toString().trim()

        if (host.isEmpty()) {
            Toast.makeText(this, R.string.toast_enter_host, Toast.LENGTH_SHORT).show()
            return
        }
        if (topic.isEmpty()) {
            Toast.makeText(this, R.string.toast_enter_topic, Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit()
            .putString("mqtt_host", host)
            .putString("mqtt_port", port)
            .putString("mqtt_username", username)
            .putString("mqtt_password", password)
            .putString("mqtt_topic", topic)
            .apply()

        Toast.makeText(this, R.string.toast_broker_saved, Toast.LENGTH_SHORT).show()

        // Restart the service to pick up new settings if it's currently running
        if (prefs.getBoolean("service_enabled", false)) {
            stopMqttService(silent = true)
            startMqttService()
        }
    }

    private fun saveIrCodes() {
        val codesText = binding.irCodesInput.text.toString().trim()
        try {
            JSONObject(codesText)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.toast_invalid_json, Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("ir_codes", codesText).apply()
        Toast.makeText(this, R.string.toast_codes_saved, Toast.LENGTH_SHORT).show()
    }

    private fun startMqttService() {
        val host = prefs.getString("mqtt_host", "").orEmpty()
        val topic = prefs.getString("mqtt_topic", "").orEmpty()
        if (host.isBlank() || topic.isBlank()) {
            Toast.makeText(this, R.string.toast_configure_first, Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit().putBoolean("service_enabled", true).apply()
        val intent = Intent(this, IrMqttService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateStatusUI(IrMqttService.STATUS_CONNECTING)
    }

    private fun stopMqttService(silent: Boolean = false) {
        prefs.edit().putBoolean("service_enabled", false).apply()
        stopService(Intent(this, IrMqttService::class.java))
        if (!silent) {
            updateStatusUI(IrMqttService.STATUS_DISCONNECTED)
        }
    }

    private fun testTransmit() {
        val commandName = binding.testCommandInput.text.toString().trim()
        if (commandName.isEmpty()) {
            Toast.makeText(this, R.string.toast_enter_command, Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit().putString("last_test_command", commandName).apply()

        val manager = irManager
        if (manager == null || !manager.hasIrEmitter()) {
            Toast.makeText(this, R.string.toast_no_ir_hardware, Toast.LENGTH_SHORT).show()
            return
        }

        val codeDef = try {
            JSONObject(prefs.getString("ir_codes", "{}").orEmpty()).optJSONObject(commandName)
        } catch (e: Exception) {
            null
        }

        if (codeDef == null) {
            Toast.makeText(this, getString(R.string.toast_unknown_code, commandName), Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val frequency = codeDef.optInt("frequency", 38000)
            val arr = codeDef.getJSONArray("pattern")
            val pattern = IntArray(arr.length()) { i -> arr.getInt(i) }
            manager.transmit(frequency, pattern)
            Toast.makeText(this, getString(R.string.toast_transmitted, commandName), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_transmit_failed, e.message), Toast.LENGTH_LONG).show()
        }
    }

    private fun updateStatusUI(status: String) {
        val (textRes, colorRes, iconRes) = when (status) {
            IrMqttService.STATUS_CONNECTED -> Triple(R.string.status_connected, R.color.status_active, R.drawable.ic_status_active)
            IrMqttService.STATUS_CONNECTING -> Triple(R.string.status_connecting, R.color.status_connecting, R.drawable.ic_status_inactive)
            IrMqttService.STATUS_ERROR -> Triple(R.string.status_error, R.color.status_inactive, R.drawable.ic_status_inactive)
            else -> Triple(R.string.status_disconnected, R.color.status_inactive, R.drawable.ic_status_inactive)
        }
        binding.statusText.setText(textRes)
        binding.statusText.setTextColor(getColor(colorRes))
        binding.statusIndicator.setImageResource(iconRes)

        val running = prefs.getBoolean("service_enabled", false)
        binding.startServiceButton.isEnabled = !running
        binding.stopServiceButton.isEnabled = running
    }

    private fun defaultIrCodes(): String {
        return JSONObject().apply {
            put("ac_on", JSONObject().apply {
                put("frequency", 38000)
                put("pattern", org.json.JSONArray(listOf(9000, 4500, 560, 560, 560, 1690, 560, 560)))
            })
        }.toString(2)
    }
}
