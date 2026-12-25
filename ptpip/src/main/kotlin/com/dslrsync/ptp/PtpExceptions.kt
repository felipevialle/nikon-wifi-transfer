package com.dslrsync.ptp

import java.io.IOException

/** Base para erros de protocolo (não de rede). */
open class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A câmera respondeu a uma operação com um código diferente de OK. */
class PtpResponseException(val operation: Int, val code: Int) :
    PtpException("Operação 0x%04X falhou: %s".format(operation, PtpResponseCode.name(code)))

/** Dados recebidos não seguem o formato esperado. */
class PtpProtocolException(message: String) : IOException(message)

/** A câmera recusou a conexão PTP/IP (Init Fail). */
class PtpIpInitException(val reason: Int) :
    IOException("A câmera recusou a conexão (Init Fail, motivo 0x%08X)".format(reason))
