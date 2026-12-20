package app.homing.transport

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Minimal SOCKS5 client (RFC 1928), used to ask the local Tor process to connect to an .onion address. */
object Socks5 {
    /** Tor's meanings for SOCKS reply codes, including its onion-service extensions. */
    private val REPLIES = mapOf(
        1 to "general failure", 2 to "not allowed", 3 to "network unreachable", 4 to "host unreachable (onion service not found or not published yet)",
        5 to "connection refused", 6 to "timed out", 7 to "command not supported", 8 to "address type not supported",
        0xF0 to "onion service descriptor not found", 0xF1 to "onion service descriptor invalid", 0xF2 to "onion introduction failed",
        0xF3 to "onion rendezvous failed", 0xF4 to "onion service missing client authorisation", 0xF5 to "wrong onion client authorisation",
        0xF6 to "invalid onion address", 0xF7 to "onion introduction timed out",
    )

    fun connect(proxyHost: String, proxyPort: Int, host: String, port: Int, timeoutMs: Int): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            val input = DataInputStream(socket.getInputStream())

            out.write(byteArrayOf(5, 1, 0)) // version 5, one method: no authentication
            out.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) throw IOException("SOCKS: no acceptable method")

            val name = host.toByteArray(Charsets.US_ASCII)
            require(name.size in 1..255)
            out.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
            out.flush()

            if (input.readUnsignedByte() != 5) throw IOException("SOCKS: bad reply")
            val reply = input.readUnsignedByte()
            input.readUnsignedByte() // reserved
            when (input.readUnsignedByte()) {
                1 -> input.skipBytes(4)
                3 -> input.skipBytes(input.readUnsignedByte())
                4 -> input.skipBytes(16)
                else -> throw IOException("SOCKS: bad address type")
            }
            input.skipBytes(2)
            if (reply != 0) throw IOException("SOCKS: " + (REPLIES[reply] ?: "error $reply"))
            return socket
        } catch (e: Exception) {
            socket.close()
            throw if (e is IOException) e else IOException(e)
        }
    }
}
