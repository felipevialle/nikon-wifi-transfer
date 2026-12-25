package com.dslrsync.app.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address

/** Como chegar à rede da câmera. */
sealed interface WifiMode {
    /** O app pede ao Android para conectar numa rede cujo SSID começa com [ssidPrefix]. */
    data class Specifier(val ssidPrefix: String, val password: String) : WifiMode

    /** O usuário já conectou o celular na rede da câmera pelas configurações do Android. */
    data object CurrentWifi : WifiMode
}

/** Rede Wi-Fi da câmera em uso e o IP provável da câmera nela. */
data class CameraNetwork(val network: Network, val cameraIp: String?)

sealed interface WifiStatus {
    data object Idle : WifiStatus
    data object Requesting : WifiStatus
    data class Connected(val camera: CameraNetwork) : WifiStatus
    data object Lost : WifiStatus
    data object Unavailable : WifiStatus
}

class WifiUnavailableException(message: String) : IOException(message)

/**
 * Mantém um pedido de rede (NetworkRequest) para o Wi-Fi da câmera. Enquanto o pedido estiver
 * registrado, o Android não derruba a conexão por ela "não ter internet", e o tráfego do app
 * pode usar essa rede via [Network.getSocketFactory] mesmo com os dados móveis ativos.
 */
class CameraWifi(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val _status = MutableStateFlow<WifiStatus>(WifiStatus.Idle)
    val status: StateFlow<WifiStatus> = _status.asStateFlow()

    val current: CameraNetwork? get() = (_status.value as? WifiStatus.Connected)?.camera

    @Synchronized
    fun request(mode: WifiMode, timeoutMs: Int = 90_000) {
        releaseLocked()
        val builder = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (mode is WifiMode.Specifier) {
            val spec = WifiNetworkSpecifier.Builder()
                .setSsidPattern(PatternMatcher(mode.ssidPrefix, PatternMatcher.PATTERN_PREFIX))
                .apply { if (mode.password.isNotEmpty()) setWpa2Passphrase(mode.password) }
                .build()
            builder.setNetworkSpecifier(spec)
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _status.value = WifiStatus.Connected(CameraNetwork(network, guessCameraIp(cm.getLinkProperties(network))))
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val cur = current ?: return
                if (cur.network == network) {
                    _status.value = WifiStatus.Connected(CameraNetwork(network, guessCameraIp(linkProperties) ?: cur.cameraIp))
                }
            }

            override fun onLost(network: Network) {
                if (current?.network == network) _status.value = WifiStatus.Lost
            }

            override fun onUnavailable() {
                _status.value = WifiStatus.Unavailable
            }
        }
        callback = cb
        _status.value = WifiStatus.Requesting
        cm.requestNetwork(builder.build(), cb, timeoutMs)
    }

    /** Espera a rede ficar disponível. */
    suspend fun awaitConnected(timeoutMs: Long): CameraNetwork {
        val result = withTimeoutOrNull(timeoutMs) {
            status.first { it is WifiStatus.Connected || it is WifiStatus.Unavailable || it is WifiStatus.Idle }
        }
        return when (result) {
            is WifiStatus.Connected -> result.camera
            null -> throw WifiUnavailableException("Tempo esgotado esperando o Wi-Fi da câmera")
            else -> throw WifiUnavailableException("Wi-Fi da câmera não encontrado ou conexão recusada")
        }
    }

    @Synchronized
    fun release() = releaseLocked()

    private fun releaseLocked() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        _status.value = WifiStatus.Idle
    }

    companion object {
        /** Nikon usa 192.168.1.1 no modo ponto de acesso. */
        const val DEFAULT_CAMERA_IP = "192.168.1.1"

        /** A câmera é o servidor DHCP / gateway da própria rede. */
        fun guessCameraIp(lp: LinkProperties?): String? {
            lp ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lp.dhcpServerAddress?.takeIf { !it.isAnyLocalAddress }?.hostAddress?.let { return it }
            }
            lp.routes.firstOrNull { route ->
                val gw = route.gateway
                route.isDefaultRoute && gw is Inet4Address && !gw.isAnyLocalAddress
            }?.gateway?.hostAddress?.let { return it }
            // Sem gateway: assume o .1 da sub-rede do celular.
            val own = lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address } ?: return null
            val b = own.address.copyOf()
            b[3] = 1
            return Inet4Address.getByAddress(b).hostAddress
        }
    }
}
