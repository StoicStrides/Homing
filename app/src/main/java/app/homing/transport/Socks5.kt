package app.homing.transport

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Minimal SOCKS5 client (RFC 1928), used to ask the local Tor process to connect to an .onion address. */
object Socks5 {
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
            if (reply != 0) throw IOException("SOCKS: connection failed (code $reply)")
            return socket
        } catch (e: Exception) {
            socket.close()
            throw if (e is IOException) e else IOException(e)
        }
    }
}
