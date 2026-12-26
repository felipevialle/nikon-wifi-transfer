package com.dslrsync.app.camera

import android.content.Context
import com.dslrsync.app.R
import com.dslrsync.app.download.StorageException
import com.dslrsync.app.wifi.WifiUnavailableException
import com.dslrsync.ptp.PTPIP_PORT
import com.dslrsync.ptp.PtpException
import com.dslrsync.ptp.PtpIpInitException
import com.dslrsync.ptp.PtpResponseCode
import com.dslrsync.ptp.PtpResponseException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/** The camera did not answer while opening the PTP/IP connection. */
class CameraUnreachableException(val host: String, cause: Throwable) :
    IOException("No answer from the camera at $host:$PTPIP_PORT", cause)

/** The file is no longer on the memory card (e.g. deleted on the camera). */
class FileGoneException(val filename: String) : IOException("$filename is no longer on the card")

/**
 * A user-facing error. Kept as data (not text) so it is rendered in the current app language
 * wherever it is shown.
 */
sealed interface CameraError {
    data object WifiTimeout : CameraError
    data object WifiNotFound : CameraError
    data object Refused : CameraError
    data class Unreachable(val host: String) : CameraError
    data class Communication(val host: String, val detail: String) : CameraError
    data class FileGone(val filename: String) : CameraError
    data class Protocol(val detail: String) : CameraError
    data object Timeout : CameraError
    data object ConnectionLost : CameraError
    data object Storage : CameraError
    data class Other(val detail: String) : CameraError

    fun message(context: Context): String = when (this) {
        WifiTimeout -> context.getString(R.string.error_wifi_timeout)
        WifiNotFound -> context.getString(R.string.error_wifi_not_found)
        Refused -> context.getString(R.string.error_refused)
        is Unreachable -> context.getString(R.string.error_unreachable, host)
        is Communication -> context.getString(R.string.error_communication, host, detail)
        is FileGone -> context.getString(R.string.error_file_gone, filename)
        is Protocol -> context.getString(R.string.error_protocol, detail)
        Timeout -> context.getString(R.string.error_timeout)
        ConnectionLost -> context.getString(R.string.error_connection_lost)
        Storage -> context.getString(R.string.error_storage)
        is Other -> detail
    }

    companion object {
        fun from(e: Throwable): CameraError = when (e) {
            is WifiUnavailableException -> if (e.timedOut) WifiTimeout else WifiNotFound
            is CameraUnreachableException -> when (val cause = e.cause) {
                is PtpIpInitException -> Refused
                is SocketTimeoutException, is ConnectException, is NoRouteToHostException -> Unreachable(e.host)
                else -> Communication(e.host, cause?.message ?: cause?.javaClass?.simpleName ?: "?")
            }
            is PtpIpInitException -> Refused
            is FileGoneException -> FileGone(e.filename)
            is StorageException -> Storage
            is PtpResponseException -> Protocol(PtpResponseCode.name(e.code))
            is PtpException -> Protocol(e.message ?: e.javaClass.simpleName)
            is SocketTimeoutException -> Timeout
            is IOException -> ConnectionLost
            else -> Other(e.message ?: e.javaClass.simpleName)
        }
    }
}
