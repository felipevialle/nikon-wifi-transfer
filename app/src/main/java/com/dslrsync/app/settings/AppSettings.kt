package com.dslrsync.app.settings

import android.content.Context
import androidx.core.content.edit
import com.dslrsync.ptp.PtpIpClient

/** Simple preferences stored in SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Start of the camera SSID (the D5300 broadcasts "Nikon_WU2_xxxxxxxxxxxx"). */
    var ssidPrefix: String
        get() {
            val stored = prefs.getString(KEY_SSID_PREFIX, null)
            // v0.1.0 shipped with a wrong default; replace it if the user never changed it.
            return if (stored == null || stored == LEGACY_DEFAULT_SSID_PREFIX) DEFAULT_SSID_PREFIX else stored
        }
        set(value) = prefs.edit { putString(KEY_SSID_PREFIX, value.trim()) }

    /** WPA2 passphrase (empty for an open network, the camera default). */
    var wifiPassword: String
        get() = prefs.getString(KEY_PASSWORD, "") ?: ""
        set(value) = prefs.edit { putString(KEY_PASSWORD, value) }

    /** Manual camera IP; empty = detect automatically. */
    var cameraIp: String
        get() = prefs.getString(KEY_CAMERA_IP, "") ?: ""
        set(value) = prefs.edit { putString(KEY_CAMERA_IP, value.trim()) }

    /** Fixed PTP/IP GUID of the app, so the camera always sees the same client. */
    val clientGuid: ByteArray by lazy {
        val stored = prefs.getString(KEY_GUID, null)
        if (stored != null && stored.length == 32) {
            ByteArray(16) { i -> stored.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } else {
            val guid = PtpIpClient.randomGuid()
            prefs.edit { putString(KEY_GUID, guid.joinToString("") { "%02x".format(it) }) }
            guid
        }
    }

    companion object {
        const val DEFAULT_SSID_PREFIX = "Nikon_WU2"
        private const val LEGACY_DEFAULT_SSID_PREFIX = "D5300"
        private const val KEY_SSID_PREFIX = "ssid_prefix"
        private const val KEY_PASSWORD = "wifi_password"
        private const val KEY_CAMERA_IP = "camera_ip"
        private const val KEY_GUID = "client_guid"
    }
}
