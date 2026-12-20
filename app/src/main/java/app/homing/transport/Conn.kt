package app.homing.transport

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/** A two-way byte stream to the partner's phone: a TCP socket or a local (Unix) socket from Tor. */
interface Conn : Closeable {
    val input: InputStream
    val output: OutputStream

    /** How long a read may wait before giving up. */
    fun setReadTimeout(ms: Int)
}

class SocketConn(private val socket: Socket) : Conn {
    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()
    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }
    override fun close() = socket.close()
}
