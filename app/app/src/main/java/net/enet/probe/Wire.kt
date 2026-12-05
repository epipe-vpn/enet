package net.enet.probe

import java.io.ByteArrayOutputStream

/**
 * Minimal protobuf codec for `proto/api.proto`.
 *
 * Only four messages are needed and the field set is tiny, so a hand-written
 * codec avoids pulling protoc/protobuf into the Android build. Field numbers
 * must stay in sync with the `.proto` file.
 */
object Wire {

    data class Check(val id: String, val target: String)

    /** `Envelope { hello { app_version, os, arch } }` */
    fun hello(appVersion: String, os: String, arch: String): ByteArray {
        val body = Encoder()
        body.string(1, appVersion)
        body.string(2, os)
        body.string(3, arch)
        val envelope = Encoder()
        envelope.message(1, body.toByteArray())
        return envelope.toByteArray()
    }

    /** `Envelope { result { id, duration_ms, error } }` */
    fun result(id: String, durationMs: Long, error: String): ByteArray {
        val body = Encoder()
        body.string(1, id)
        body.int64(2, durationMs)
        body.string(3, error)
        val envelope = Encoder()
        envelope.message(3, body.toByteArray())
        return envelope.toByteArray()
    }

    /** Parses `Envelope { check { target, id } }`; returns null for other payloads. */
    fun decodeCheck(data: ByteArray): Check? {
        val envelope = Decoder(data)
        var body: ByteArray? = null
        while (!envelope.eof()) {
            val tag = envelope.tag()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 2 && wire == 2) body = envelope.bytes() else envelope.skip(wire)
        }
        val payload = body ?: return null

        var id = ""
        var target = ""
        val check = Decoder(payload)
        while (!check.eof()) {
            val tag = check.tag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == 2 -> target = check.string()
                field == 2 && wire == 2 -> id = check.string()
                else -> check.skip(wire)
            }
        }
        return Check(id = id, target = target)
    }
}

private class Encoder {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    fun string(field: Int, value: String) {
        if (value.isEmpty()) return // proto3 default, safe to omit
        val raw = value.toByteArray(Charsets.UTF_8)
        tag(field, 2)
        varint(raw.size.toLong())
        out.write(raw)
    }

    fun int64(field: Int, value: Long) {
        if (value == 0L) return
        tag(field, 0)
        varint(value)
    }

    fun message(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    private fun varint(value: Long) {
        var v = value
        while (true) {
            if (v and 0x7FL.inv() == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }
}

private class Decoder(private val buf: ByteArray) {
    private var pos = 0

    fun eof(): Boolean = pos >= buf.size

    fun tag(): Int {
        val value = varint()
        require(value >= 0 && value <= Int.MAX_VALUE.toLong()) { "bad protobuf tag" }
        return value.toInt()
    }

    fun string(): String = String(bytes(), Charsets.UTF_8)

    fun bytes(): ByteArray {
        val len = varint()
        require(len >= 0 && len <= (buf.size - pos).toLong()) { "truncated message" }
        val out = buf.copyOfRange(pos, pos + len.toInt())
        pos += len.toInt()
        return out
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> advance(8)
            2 -> advance(varint().toInt())
            5 -> advance(4)
            else -> throw IllegalArgumentException("unsupported wire type $wire")
        }
    }

    private fun advance(n: Int) {
        require(n >= 0 && n <= buf.size - pos) { "truncated message" }
        pos += n
    }

    private fun varint(): Long {
        var shift = 0
        var result = 0L
        while (shift < 64) {
            require(pos < buf.size) { "truncated varint" }
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        throw IllegalArgumentException("varint too long")
    }
}
