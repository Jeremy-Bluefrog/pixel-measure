package com.example.logic.ai

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

data class OnnxOpsetImport(
    val domain: String,
    val version: Long
)

data class OnnxModelHeaderInfo(
    val irVersion: Long,
    val opsetImports: List<OnnxOpsetImport>,
    val primaryOpsetVersion: Long
)

/**
 * Lightweight zero-dependency Protobuf wire parser for ONNX `ModelProto` headers.
 * Inspects `ir_version` (field 1) and `opset_import` (field 8) directly from `.onnx` bytes
 * before allocating native inference sessions, gating Opset 11..18 compatibility deterministically.
 */
object OnnxHeaderParser {

    private const val FIELD_IR_VERSION = 1
    private const val FIELD_OPSET_IMPORT = 8
    private const val OPSET_FIELD_DOMAIN = 1
    private const val OPSET_FIELD_VERSION = 2

    private const val WIRE_VARINT = 0
    private const val WIRE_64BIT = 1
    private const val WIRE_LENGTH_DELIMITED = 2
    private const val WIRE_32BIT = 5

    fun parseFile(file: File, maxHeaderScanBytes: Long = 2L * 1024L * 1024L): Result<OnnxModelHeaderInfo> {
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return Result.failure(IllegalArgumentException("ONNX 檔案不存在或為空：${file.name}"))
        }
        return BufferedInputStream(FileInputStream(file)).use { input ->
            parseStream(input, maxHeaderScanBytes)
        }
    }

    fun parseBytes(bytes: ByteArray): Result<OnnxModelHeaderInfo> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("ONNX 位元組為空"))
        }
        return bytes.inputStream().use { parseStream(it, bytes.size.toLong()) }
    }

    private fun parseStream(input: InputStream, maxScanBytes: Long): Result<OnnxModelHeaderInfo> {
        val reader = ProtoReader(input, maxScanBytes)
        var irVersion = -1L
        val opsets = mutableListOf<OnnxOpsetImport>()

        return try {
            while (reader.bytesRead < maxScanBytes) {
                val tag = reader.readTagOrNull() ?: break
                val fieldNum = (tag ushr 3).toInt()
                val wireType = (tag and 0x7L).toInt()

                when {
                    fieldNum == FIELD_IR_VERSION && wireType == WIRE_VARINT -> {
                        irVersion = reader.readVarint()
                    }
                    fieldNum == FIELD_OPSET_IMPORT && wireType == WIRE_LENGTH_DELIMITED -> {
                        val len = reader.readVarint().toInt()
                        if (len < 0 || len > 4096) {
                            return Result.failure(IllegalArgumentException("無效的 ONNX opset_import 長度：$len"))
                        }
                        val subBytes = reader.readExactBytes(len)
                        opsets.add(parseOpsetImport(subBytes))
                    }
                    else -> {
                        // Skip graph payload (field 7) and metadata once irVersion & opsets are found if large
                        if (fieldNum == 7 && opsets.isNotEmpty() && irVersion > 0L) {
                            break
                        }
                        reader.skipField(wireType)
                    }
                }
            }

            if (opsets.isEmpty()) {
                return Result.failure(IllegalArgumentException("ONNX 標頭缺少 opset_import 欄位"))
            }

            val primaryOpset = opsets.firstOrNull {
                it.domain.isEmpty() || it.domain == "ai.onnx"
            }?.version ?: opsets.first().version

            Result.success(
                OnnxModelHeaderInfo(
                    irVersion = irVersion,
                    opsetImports = opsets,
                    primaryOpsetVersion = primaryOpset
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("無法解析 ONNX 模型標頭：${e.message}", e))
        }
    }

    private fun parseOpsetImport(bytes: ByteArray): OnnxOpsetImport {
        val reader = ProtoReader(bytes.inputStream(), bytes.size.toLong())
        var domain = ""
        var version = 0L
        while (true) {
            val tag = reader.readTagOrNull() ?: break
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNum == OPSET_FIELD_DOMAIN && wireType == WIRE_LENGTH_DELIMITED -> {
                    val len = reader.readVarint().toInt().coerceIn(0, 1024)
                    domain = reader.readExactBytes(len).toString(Charsets.UTF_8)
                }
                fieldNum == OPSET_FIELD_VERSION && wireType == WIRE_VARINT -> {
                    version = reader.readVarint()
                }
                else -> reader.skipField(wireType)
            }
        }
        return OnnxOpsetImport(domain = domain, version = version)
    }

    private class ProtoReader(
        private val stream: InputStream,
        private val limitBytes: Long
    ) {
        var bytesRead: Long = 0L
            private set

        private fun readByte(): Int {
            if (bytesRead >= limitBytes) return -1
            val b = stream.read()
            if (b != -1) bytesRead++
            return b
        }

        fun readTagOrNull(): Long? {
            val first = readByte()
            if (first == -1) return null
            return readVarintWithFirstByte(first)
        }

        fun readVarint(): Long {
            val first = readByte()
            if (first == -1) throw IllegalStateException("Unexpected EOF reading varint")
            return readVarintWithFirstByte(first)
        }

        private fun readVarintWithFirstByte(first: Int): Long {
            var result = 0L
            var shift = 0
            var b = first
            while (true) {
                result = result or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                if (shift > 63) throw IllegalStateException("Malformed varint")
                b = readByte()
                if (b == -1) throw IllegalStateException("Unexpected EOF inside varint")
            }
        }

        fun readExactBytes(length: Int): ByteArray {
            val out = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = stream.read(out, offset, length - offset)
                if (read == -1) throw IllegalStateException("Unexpected EOF reading $length bytes")
                offset += read
                bytesRead += read
            }
            return out
        }

        fun skipBytes(count: Long) {
            var remaining = count
            val scratch = ByteArray(4096)
            while (remaining > 0L) {
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val read = stream.read(scratch, 0, toRead)
                if (read == -1) throw IllegalStateException("Unexpected EOF skipping bytes")
                remaining -= read
                bytesRead += read
            }
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                WIRE_VARINT -> readVarint()
                WIRE_64BIT -> skipBytes(8L)
                WIRE_LENGTH_DELIMITED -> {
                    val len = readVarint()
                    if (len < 0L) throw IllegalStateException("Negative length-delimited field")
                    skipBytes(len)
                }
                WIRE_32BIT -> skipBytes(4L)
                else -> throw IllegalStateException("Unsupported protobuf wire type $wireType")
            }
        }
    }
}
