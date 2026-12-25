@file:Suppress("ALL")
package app.homing.stress.oldwire.v10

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
        /** More circles making up the place, after the first. */
        val extraAreas: List<app.homing.places.Circle> = emptyList(),
    ) : WireMessage()

    /** A small picture: [key] is "avatar" (the sender's own) or "item:<id>". Empty [image] removes it. */
    class Picture(val id: Long, val key: String, val updatedAt: Long, val image: ByteArray) : WireMessage() {
        fun copy(id: Long) = Picture(id, key, updatedAt, image)
        override fun equals(other: Any?) =
            other is Picture && other.id == id && other.key == key && other.updatedAt == updatedAt && other.image.contentEquals(image)
        override fun hashCode() = key.hashCode()
    }

    /**
     * An item and who has it. [holder] is relative to the sender: [HOLDER_SENDER], [HOLDER_RECEIVER] or
     * [HOLDER_NONE] (left at [leftPlaceId] or at [leftLatitude], [leftLongitude]).
     */
    data class Item(
        val id: Long,
        val itemId: String,
        val name: String,
        val emoji: String,
        val holder: Int,
        val leftPlaceId: String,
        val leftLatitude: Double,
        val leftLongitude: Double,
        val remind: Boolean,
        val hasPicture: Boolean,
        val updatedAt: Long,
        val deleted: Boolean,
    ) : WireMessage()

    /** A correction to the sender's own timeline. Empty [placeId]: those positions were wrong. */
    data class Correction(
        val id: Long,
        val correctionId: String,
        val start: Long,
        val end: Long,
        val placeId: String,
        val updatedAt: Long,
        val deleted: Boolean,
        /** Whose timeline: the sender's own, or (false) the receiver's. */
        val senderTimeline: Boolean = true,
        val spotLat: Double = Double.NaN,
        val spotLon: Double = Double.NaN,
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
                    out.writeShort(extraAreas.size)
                    extraAreas.forEach { out.writeDouble(it.latitude); out.writeDouble(it.longitude); out.writeInt(it.radiusM) }
                }
                is Picture -> {
                    require(image.size <= MAX_PICTURE_BYTES)
                    out.writeByte(TYPE_PICTURE); out.writeLong(id); out.writeUTF(key); out.writeLong(updatedAt)
                    out.writeInt(image.size); out.write(image)
                }
                is Item -> {
                    out.writeByte(TYPE_ITEM); out.writeLong(id); out.writeUTF(itemId); out.writeUTF(name); out.writeUTF(emoji)
                    out.writeByte(holder); out.writeUTF(leftPlaceId); out.writeDouble(leftLatitude); out.writeDouble(leftLongitude)
                    out.writeBoolean(remind); out.writeBoolean(hasPicture); out.writeLong(updatedAt); out.writeBoolean(deleted)
                }
                is Correction -> {
                    out.writeByte(TYPE_CORRECTION); out.writeLong(id); out.writeUTF(correctionId); out.writeLong(start); out.writeLong(end)
                    out.writeUTF(placeId); out.writeLong(updatedAt); out.writeBoolean(deleted)
                    out.writeBoolean(senderTimeline); out.writeDouble(spotLat); out.writeDouble(spotLon)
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
        private const val TYPE_PICTURE = 7
        private const val TYPE_ITEM = 8
        private const val TYPE_CORRECTION = 9
        const val MAX_PICTURE_BYTES = 48_000
        const val HOLDER_NONE = 0
        const val HOLDER_SENDER = 1
        const val HOLDER_RECEIVER = 2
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
                TYPE_PICTURE -> {
                    val id = input.readLong()
                    val key = input.readUTF()
                    val updatedAt = input.readLong()
                    val size = input.readInt()
                    require(size in 0..MAX_PICTURE_BYTES) { "Picture too large" }
                    Picture(id, key, updatedAt, ByteArray(size).also { input.readFully(it) })
                }
                TYPE_CORRECTION -> Correction(
                    id = input.readLong(), correctionId = input.readUTF(), start = input.readLong(), end = input.readLong(),
                    placeId = input.readUTF(), updatedAt = input.readLong(), deleted = input.readBoolean(),
                ).let { c ->
                    // Messages from before corrections could be made on the partner's timeline stop here.
                    if (input.available() >= 17) c.copy(senderTimeline = input.readBoolean(), spotLat = input.readDouble(), spotLon = input.readDouble()) else c
                }
                TYPE_ITEM -> Item(
                    id = input.readLong(), itemId = input.readUTF(), name = input.readUTF(), emoji = input.readUTF(),
                    holder = input.readUnsignedByte(), leftPlaceId = input.readUTF(),
                    leftLatitude = input.readDouble(), leftLongitude = input.readDouble(),
                    remind = input.readBoolean(), hasPicture = input.readBoolean(), updatedAt = input.readLong(), deleted = input.readBoolean(),
                )
                TYPE_PLACE -> Place(
                    id = input.readLong(), placeId = input.readUTF(), name = input.readUTF(),
                    latitude = input.readDouble(), longitude = input.readDouble(), radiusM = input.readInt(),
                    updatedAt = input.readLong(), deleted = input.readBoolean(),
                    // Absent in messages from before places could have several circles.
                    extraAreas = if (input.available() >= 2) {
                        List(input.readUnsignedShort().coerceAtMost(app.homing.places.Circle.MAX_PER_PLACE)) {
                            app.homing.places.Circle(input.readDouble(), input.readDouble(), input.readInt())
                        }
                    } else {
                        emptyList()
                    },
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
