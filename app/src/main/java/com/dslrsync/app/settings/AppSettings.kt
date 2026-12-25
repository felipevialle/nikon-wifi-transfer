package com.dslrsync.app.settings

import android.content.Context
import androidx.core.content.edit
import com.dslrsync.ptp.PtpIpClient

/** Preferências simples guardadas em SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Início do SSID da câmera (a D5300 anuncia "D5300_xxxxxxx"). */
    var ssidPrefix: String
        get() = prefs.getString(KEY_SSID_PREFIX, DEFAULT_SSID_PREFIX) ?: DEFAULT_SSID_PREFIX
        set(value) = prefs.edit { putString(KEY_SSID_PREFIX, value.trim()) }

    /** Senha WPA2 (vazia para rede aberta, o padrão da D5300). */
    var wifiPassword: String
        get() = prefs.getString(KEY_PASSWORD, "") ?: ""
        set(value) = prefs.edit { putString(KEY_PASSWORD, value) }

    /** IP manual da câmera; vazio = detectar automaticamente. */
    var cameraIp: String
        get() = prefs.getString(KEY_CAMERA_IP, "") ?: ""
        set(value) = prefs.edit { putString(KEY_CAMERA_IP, value.trim()) }

    /** GUID fixo do app no PTP/IP, para a câmera ver sempre o mesmo cliente. */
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
        const val DEFAULT_SSID_PREFIX = "D5300"
        private const val KEY_SSID_PREFIX = "ssid_prefix"
        private const val KEY_PASSWORD = "wifi_password"
        private const val KEY_CAMERA_IP = "camera_ip"
        private const val KEY_GUID = "client_guid"
    }
}
