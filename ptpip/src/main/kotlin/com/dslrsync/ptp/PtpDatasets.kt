package com.dslrsync.ptp

/** Dataset DeviceInfo (PTP 5.5.1). */
data class DeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Int,
    val vendorExtensionVersion: Int,
    val vendorExtensionDesc: String,
    val functionalMode: Int,
    val operationsSupported: Set<Int>,
    val eventsSupported: Set<Int>,
    val devicePropertiesSupported: Set<Int>,
    val captureFormats: List<Int>,
    val imageFormats: List<Int>,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    fun supports(operation: Int): Boolean = operation in operationsSupported

    fun encode(): ByteArray = PtpWriter(256)
        .u16(standardVersion)
        .u32(vendorExtensionId)
        .u16(vendorExtensionVersion)
        .ptpString(vendorExtensionDesc)
        .u16(functionalMode)
        .u16Array(operationsSupported.toList())
        .u16Array(eventsSupported.toList())
        .u16Array(devicePropertiesSupported.toList())
        .u16Array(captureFormats)
        .u16Array(imageFormats)
        .ptpString(manufacturer)
        .ptpString(model)
        .ptpString(deviceVersion)
        .ptpString(serialNumber)
        .toByteArray()

    companion object {
        fun parse(data: ByteArray): DeviceInfo {
            val r = PtpReader(data)
            return DeviceInfo(
                standardVersion = r.u16(),
                vendorExtensionId = r.u32(),
                vendorExtensionVersion = r.u16(),
                vendorExtensionDesc = r.ptpString(),
                functionalMode = r.u16(),
                operationsSupported = r.u16Array().toSet(),
                eventsSupported = r.u16Array().toSet(),
                devicePropertiesSupported = r.u16Array().toSet(),
                captureFormats = r.u16Array(),
                imageFormats = r.u16Array(),
                manufacturer = r.ptpString(),
                model = r.ptpString(),
                deviceVersion = r.ptpString(),
                serialNumber = r.ptpString(),
            )
        }
    }
}

/** Dataset ObjectInfo (PTP 5.5.2). */
data class ObjectInfo(
    val storageId: Int,
    val objectFormat: Int,
    val protectionStatus: Int,
    /** Tamanho em bytes (u32). */
    val compressedSize: Long,
    val thumbFormat: Int,
    val thumbCompressedSize: Long,
    val thumbPixWidth: Int,
    val thumbPixHeight: Int,
    val imagePixWidth: Int,
    val imagePixHeight: Int,
    val imageBitDepth: Int,
    val parentObject: Int,
    val associationType: Int,
    val associationDesc: Int,
    val sequenceNumber: Int,
    val filename: String,
    /** Formato ISO 8601 compacto: YYYYMMDDThhmmss[.s][Z|+hhmm]. */
    val captureDate: String,
    val modificationDate: String,
    val keywords: String,
) {
    val isFolder: Boolean get() = objectFormat == PtpObjectFormat.ASSOCIATION

    fun encode(): ByteArray = PtpWriter(128)
        .u32(storageId)
        .u16(objectFormat)
        .u16(protectionStatus)
        .u32(compressedSize)
        .u16(thumbFormat)
        .u32(thumbCompressedSize)
        .u32(thumbPixWidth)
        .u32(thumbPixHeight)
        .u32(imagePixWidth)
        .u32(imagePixHeight)
        .u32(imageBitDepth)
        .u32(parentObject)
        .u16(associationType)
        .u32(associationDesc)
        .u32(sequenceNumber)
        .ptpString(filename)
        .ptpString(captureDate)
        .ptpString(modificationDate)
        .ptpString(keywords)
        .toByteArray()

    companion object {
        fun parse(data: ByteArray): ObjectInfo {
            val r = PtpReader(data)
            return ObjectInfo(
                storageId = r.u32(),
                objectFormat = r.u16(),
                protectionStatus = r.u16(),
                compressedSize = r.u32Long(),
                thumbFormat = r.u16(),
                thumbCompressedSize = r.u32Long(),
                thumbPixWidth = r.u32(),
                thumbPixHeight = r.u32(),
                imagePixWidth = r.u32(),
                imagePixHeight = r.u32(),
                imageBitDepth = r.u32(),
                parentObject = r.u32(),
                associationType = r.u16(),
                associationDesc = r.u32(),
                sequenceNumber = r.u32(),
                filename = r.ptpString(),
                // Alguns firmwares omitem os campos finais; trate-os como opcionais.
                captureDate = if (r.remaining > 0) r.ptpString() else "",
                modificationDate = if (r.remaining > 0) r.ptpString() else "",
                keywords = if (r.remaining > 0) r.ptpString() else "",
            )
        }
    }
}

/** Evento assíncrono enviado pela câmera. */
data class PtpEvent(val code: Int, val transactionId: Int, val params: IntArray) {
    override fun equals(other: Any?): Boolean =
        other is PtpEvent && code == other.code && transactionId == other.transactionId && params.contentEquals(other.params)

    override fun hashCode(): Int = 31 * (31 * code + transactionId) + params.contentHashCode()
}

/** Resposta de uma operação. */
class PtpResponse(val code: Int, val transactionId: Int, val params: IntArray) {
    val isOk: Boolean get() = code == PtpResponseCode.OK
}

/** Recebe os dados de uma transação conforme chegam (streaming). */
interface PtpDataReceiver {
    /** Tamanho total anunciado pela câmera (pode ser 0xFFFFFFFFFFFFFFFF se desconhecido). */
    fun onStart(totalLength: Long) {}

    fun onData(buffer: ByteArray, offset: Int, length: Int)
}
