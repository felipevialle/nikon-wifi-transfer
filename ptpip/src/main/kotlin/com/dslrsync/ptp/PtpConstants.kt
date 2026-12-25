package com.dslrsync.ptp

/** Porta TCP padrão do PTP/IP (CIPA DC-005). */
const val PTPIP_PORT = 15740

/** Versão de protocolo PTP/IP 1.0 (minor 0 nos 16 bits baixos, major 1 nos altos). */
internal const val PTPIP_PROTOCOL_VERSION = 0x00010000

/** Tipos de pacote PTP/IP. */
object PtpIpPacketType {
    const val INIT_COMMAND_REQUEST = 1
    const val INIT_COMMAND_ACK = 2
    const val INIT_EVENT_REQUEST = 3
    const val INIT_EVENT_ACK = 4
    const val INIT_FAIL = 5
    const val OPERATION_REQUEST = 6
    const val OPERATION_RESPONSE = 7
    const val EVENT = 8
    const val START_DATA = 9
    const val DATA = 10
    const val CANCEL = 11
    const val END_DATA = 12
    const val PROBE_REQUEST = 13
    const val PROBE_RESPONSE = 14
}

/** Códigos de operação PTP usados pelo app. */
object PtpOperation {
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val GET_OBJECT_HANDLES = 0x1007
    const val GET_OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val GET_PARTIAL_OBJECT = 0x101B

    /** Nikon: miniatura maior (preview ~ 640px), nem todos os modelos suportam. */
    const val NIKON_GET_LARGE_THUMB = 0x90C4
}

/** Códigos de resposta PTP. */
object PtpResponseCode {
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val SESSION_NOT_OPEN = 0x2003
    const val INVALID_TRANSACTION_ID = 0x2004
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val PARAMETER_NOT_SUPPORTED = 0x2006
    const val INCOMPLETE_TRANSFER = 0x2007
    const val INVALID_STORAGE_ID = 0x2008
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val STORE_NOT_AVAILABLE = 0x2013
    const val ACCESS_DENIED = 0x200F
    const val NO_THUMBNAIL_PRESENT = 0x2010
    const val DEVICE_BUSY = 0x2019
    const val SESSION_ALREADY_OPEN = 0x201E
    const val TRANSACTION_CANCELLED = 0x201F

    fun name(code: Int): String = when (code) {
        OK -> "OK"
        GENERAL_ERROR -> "GeneralError"
        SESSION_NOT_OPEN -> "SessionNotOpen"
        INVALID_TRANSACTION_ID -> "InvalidTransactionID"
        OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
        PARAMETER_NOT_SUPPORTED -> "ParameterNotSupported"
        INCOMPLETE_TRANSFER -> "IncompleteTransfer"
        INVALID_STORAGE_ID -> "InvalidStorageID"
        INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
        STORE_NOT_AVAILABLE -> "StoreNotAvailable"
        ACCESS_DENIED -> "AccessDenied"
        NO_THUMBNAIL_PRESENT -> "NoThumbnailPresent"
        DEVICE_BUSY -> "DeviceBusy"
        SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        TRANSACTION_CANCELLED -> "TransactionCancelled"
        else -> "0x%04X".format(code)
    }
}

/** Formatos de objeto PTP relevantes. */
object PtpObjectFormat {
    const val UNDEFINED = 0x3000
    const val ASSOCIATION = 0x3001
    const val AVI = 0x300A
    const val MPEG = 0x300B
    const val QUICKTIME = 0x300D
    const val EXIF_JPEG = 0x3801
    const val TIFF_EP = 0x3802
    const val JFIF = 0x3808
    const val TIFF = 0x380D
}

/** Valor "todas as mídias" para StorageID. */
const val PTP_ALL_STORAGES: Int = -1 // 0xFFFFFFFF
