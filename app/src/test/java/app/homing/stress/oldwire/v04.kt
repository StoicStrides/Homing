@file:Suppress("ALL")
package app.homing.stress.oldwire.v04

import app.homing.transport.*

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Messages exchanged between the two phones, inside the encrypted session. */
sealed class WireMessage {
    data class Location(
        val id: Long,
        val time: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracyM: Float,
        val speedMps: Float?,
        val batteryPercent: Int,
        val source: String,
    ) : WireMessage()

    /** Confirms receipt, so the sender can drop these from its outbox. */
    data class Ack(val ids: List<Long>) : WireMessage()

    /** A safety event such as a duress unlock. */
    data class Event(val id: Long, val time: Long, val kind: String) : WireMessage()

    /**
     * A marked place, created, edited or deleted on either phone. The newest edit wins
     * ([updatedAt]); deletions are kept as [deleted] records so they reach the other phone too.
     */
    data class Place(
        val id: Long,
        val placeId: String,
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val radiusM: Int,
        val updatedAt: Long,
        val deleted: Boolean,
    ) : WireMessage()

    data object Ping : WireMessage()
    data object Pong : WireMessage()

    /** A message type from a newer version of Homing: ignored, so the two phones can be updated at different times. */
    data class Unknown(val type: Int) : WireMessage()

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            when (this) {
                is Location -> {
                    out.writeByte(TYPE_LOCATION)
                    out.writeLong(id); out.writeLong(time)
                    out.writeDouble(latitude); out.writeDouble(longitude)
                    out.writeFloat(accuracyM); out.writeFloat(speedMps ?: Float.NaN)
                    out.writeByte(batteryPercent.coerceIn(0, 100)); out.writeUTF(source)
                }
                is Ack -> {
                    require(ids.size <= MAX_ACK_IDS)
                    out.writeByte(TYPE_ACK); out.writeShort(ids.size); ids.forEach(out::writeLong)
                }
                is Event -> {
                    out.writeByte(TYPE_EVENT); out.writeLong(id); out.writeLong(time); out.writeUTF(kind)
                }
                is Place -> {
                    out.writeByte(TYPE_PLACE); out.writeLong(id); out.writeUTF(placeId); out.writeUTF(name)
                    out.writeDouble(latitude); out.writeDouble(longitude); out.writeInt(radiusM)
                    out.writeLong(updatedAt); out.writeBoolean(deleted)
                }
                Ping -> out.writeByte(TYPE_PING)
                Pong -> out.writeByte(TYPE_PONG)
                is Unknown -> throw IllegalArgumentException("Can't send an unknown message")
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        private const val TYPE_LOCATION = 1
        private const val TYPE_ACK = 2
        private const val TYPE_EVENT = 3
        private const val TYPE_PING = 4
        private const val TYPE_PONG = 5
        private const val TYPE_PLACE = 6
        const val MAX_ACK_IDS = 1000

        fun decode(bytes: ByteArray): WireMessage {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            return when (val type = input.readUnsignedByte()) {
                TYPE_LOCATION -> Location(
                    id = input.readLong(), time = input.readLong(),
                    latitude = input.readDouble(), longitude = input.readDouble(),
                    accuracyM = input.readFloat(), speedMps = input.readFloat().takeUnless { it.isNaN() },
                    batteryPercent = input.readUnsignedByte(), source = input.readUTF(),
                )
                TYPE_ACK -> Ack(List(input.readUnsignedShort()) { input.readLong() })
                TYPE_EVENT -> Event(input.readLong(), input.readLong(), input.readUTF())
                TYPE_PING -> Ping
                TYPE_PONG -> Pong
                TYPE_PLACE -> Place(
                    id = input.readLong(), placeId = input.readUTF(), name = input.readUTF(),
                    latitude = input.readDouble(), longitude = input.readDouble(), radiusM = input.readInt(),
                    updatedAt = input.readLong(), deleted = input.readBoolean(),
                )
                else -> Unknown(type)
            }
        }
    }
}

/** Length-prefixed frames on a byte stream: two bytes of length, then the data. */
class FrameIO(input: InputStream, output: OutputStream) {
    private val input = DataInputStream(input.buffered())
    private val output = DataOutputStream(output.buffered())

    fun write(frame: ByteArray) {
        require(frame.size <= MAX_FRAME) { "Frame too large" }
        synchronized(output) {
            output.writeShort(frame.size)
            output.write(frame)
            output.flush()
        }
    }

    fun read(): ByteArray {
        val length = try {
            input.readUnsignedShort()
        } catch (e: EOFException) {
            throw EOFException("Connection closed")
        }
        return ByteArray(length).also(input::readFully)
    }

    companion object {
        const val MAX_FRAME = 65_535
    }
}

/**
 * One encrypted connection to the partner's phone. The handshake proves each side holds the key
 * exchanged in person when pairing; after that every message is encrypted and authenticated, and
 * any tampering, replay or reordering breaks the connection.
 */
class PeerSession private constructor(private val io: FrameIO, private val session: NoiseKK.Session) {
    fun send(message: WireMessage) {
        synchronized(this) { io.write(session.send.encrypt(EMPTY, message.encode())) }
    }

    fun receive(): WireMessage = WireMessage.decode(session.receive.decrypt(EMPTY, io.read()))

    companion object {
        private val EMPTY = ByteArray(0)
        private val PROLOGUE = "homing/1".toByteArray()
        private const val VERSION: Byte = 1

        /** Opens a session as the side that made the connection. */
        fun connect(input: InputStream, output: OutputStream, myPrivate: ByteArray, partnerPublic: ByteArray): PeerSession {
            val io = FrameIO(input, output)
            val noise = NoiseKK.initiator(myPrivate, partnerPublic, PROLOGUE)
            io.write(noise.writeMessage(byteArrayOf(VERSION)))
            noise.readMessage(io.read())
            return PeerSession(io, noise.split())
        }

        /** Opens a session as the side that received the connection. */
        fun accept(input: InputStream, output: OutputStream, myPrivate: ByteArray, partnerPublic: ByteArray): PeerSession {
            val io = FrameIO(input, output)
            val noise = NoiseKK.responder(myPrivate, partnerPublic, PROLOGUE)
            val hello = noise.readMessage(io.read())
            if (hello.isEmpty()) throw NoiseException("Missing version")
            io.write(noise.writeMessage(byteArrayOf(VERSION)))
            return PeerSession(io, noise.split())
        }
    }
}
