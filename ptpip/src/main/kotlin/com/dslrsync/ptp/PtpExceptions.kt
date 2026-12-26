package com.dslrsync.ptp

import java.io.IOException

/** Base class for protocol (non-network) errors. */
open class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The camera answered an operation with a code other than OK. */
class PtpResponseException(val operation: Int, val code: Int) :
    PtpException("Operation 0x%04X failed: %s".format(operation, PtpResponseCode.name(code)))

/** Received data does not follow the expected format. */
class PtpProtocolException(message: String) : IOException(message)

/** The camera refused the PTP/IP connection (Init Fail). */
class PtpIpInitException(val reason: Int) :
    IOException("The camera refused the connection (Init Fail, reason 0x%08X)".format(reason))
