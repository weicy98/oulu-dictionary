package com.oulu.core.dict

import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Offline English-Chinese dictionary backed by the ECDICT database.
 *
 * The bundled table holds ~770k headwords in a 40 MB blob. It is *not* parsed
 * into memory on startup: only the fixed header and a memory-mapped window over
 * the offset table are read, and a lookup binary-searches those offsets and
 * decodes two records. Startup cost is therefore a few milliseconds and the heap
 * does not hold the dictionary.
 *
 * Record layout: `word \0 phonetic \0 translation`, with a `count`-entry LE
 * uint32 offset table directly after the header.
 */
class LocalDictionary private constructor(
    private val channel: FileChannel,
    private val buffer: ByteBuffer,
    private val count: Int,
    private val blobStart: Long,
    /** Byte order of the on-disk format; written little-endian by the builder. */
    private val order: java.nio.ByteOrder = java.nio.ByteOrder.LITTLE_ENDIAN,
) : AutoCloseable {

    /** A dictionary sense for one headword. */
    data class Entry(
        val word: String,
        val phonetic: String?,
        val definitions: List<String>,
    )

    /**
     * Looks [term] up, falling back to simple morphological guesses.
     *
     * A learner selects inflected and derived forms far more often than lemmas
     * ("convolutional", "running", "mice"), and the table only stores lemmas
     * plus whatever ECDICT records explicitly. Guessing a few common
     * transformations is far cheaper than shipping a stemmer.
     */
    fun lookup(term: String): Entry? {
        val needle = term.trim().lowercase()
        if (needle.isEmpty()) return null
        find(needle)?.let { return it }
        for (candidate in candidates(needle)) {
            find(candidate)?.let { base ->
                // Report the word the user actually asked about, not the lemma.
                return base.copy(word = term.trim())
            }
        }
        return null
    }

    /** Ordered lemma guesses, most specific first. */
    private fun candidates(word: String): List<String> = buildList {
        fun add(vararg suffixes: String) {
            for (s in suffixes) {
                if (word.length > s.length + 2 && word.endsWith(s)) {
                    add(word.dropLast(s.length))
                }
            }
        }
        // Derivational endings seen in technical text.
        add("al", "ive", "ly", "ity", "ness", "ment", "ful", "less", "ous", "ic")
        // Inflections.
        add("ies", "es", "s", "ed", "ing", "er", "est")
        // Doubled consonants (-nning -> -n) and silent e (-ing -> -e).
        if (word.length > 4) {
            val last = word[word.length - 1]
            val prev = word[word.length - 2]
            if (last == prev && last.isLetter()) addLast(word.dropLast(1))
        }
        if (word.endsWith("ing") || word.endsWith("ed")) {
            addLast(word.dropLast(3).ifEmpty { word } + "e")
            addLast(word.dropLast(2) + "e")
        }
    }

    private fun find(key: String): Entry? {
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val (word, payload) = readAt(mid) ?: return null
            val cmp = word.compareTo(key, ignoreCase = true)
            when {
                cmp == 0 -> return decode(payload)
                cmp < 0 -> lo = mid + 1
                else -> hi = mid - 1
            }
        }
        return null
    }

    /** Reads the little-endian uint32 offset of record [index]. */
    private fun readOffset(index: Int): Long {
        val bytes = ByteArray(4)
        val dup = buffer.duplicate()
        dup.position(index * 4)
        dup.get(bytes)
        return (bytes[0].toLong() and 0xFF) or
            ((bytes[1].toLong() and 0xFF) shl 8) or
            ((bytes[2].toLong() and 0xFF) shl 16) or
            ((bytes[3].toLong() and 0xFF) shl 24)
    }

    /** Reads record [index]: its headword plus the raw payload after it. */
    private fun readAt(index: Int): Pair<String, String>? {
        val start = readOffset(index)
        val end = if (index + 1 < count) {
            readOffset(index + 1)
        } else {
            channel.size() - blobStart
        }
        if (end <= start || end - start > MAX_RECORD_BYTES) return null
        val bytes = ByteArray((end - start).toInt())
        val bb = ByteBuffer.wrap(bytes)
        var read = 0
        while (read < bytes.size) {
            val n = channel.read(bb, blobStart + start + read)
            if (n <= 0) break
            read += n
        }
        val text = String(bytes, 0, read, Charsets.UTF_8)
        val parts = text.split('\u0000', limit = 3)
        if (parts.size < 2) return null
        val word = parts[0]
        val payload = if (parts.size == 3) parts[1] + '\u0000' + parts[2] else parts.getOrElse(1) { "" }
        return word to payload
    }

    private fun decode(payload: String): Entry? {
        val parts = payload.split('\u0000', limit = 2)
        val phonetic = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
        val translation = parts.getOrNull(1) ?: return null
        // ECDICT encodes newlines as a literal "\n" inside the CSV field.
        val definitions = translation
            .replace("\\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (definitions.isEmpty()) return null
        return Entry(word = "", phonetic = phonetic, definitions = definitions)
    }

    override fun close() {
        runCatching { channel.close() }
    }

    companion object {
        /**
         * `"OULU"` as a little-endian int: bytes 4F 55 4C 55 give
         * `0x4F | 0x55<<8 | 0x4C<<16 | 0x55<<24` = 0x554C554F.
         */
        private const val MAGIC = 0x554C554F
        private const val MAX_RECORD_BYTES = 64 * 1024

        /**
         * Opens the dictionary, extracting the bundled resource to [targetDir]
         * on first use.
         *
         * The blob is a jar resource, and a mapped file needs a real path on
         * disk; copying once is cheaper than re-reading 40 MB into the heap on
         * every launch.
         */
        fun open(targetDir: Path): LocalDictionary? = runCatching {
            Files.createDirectories(targetDir)
            val file = targetDir.resolve("ecdict.bin").toFile()
            // A truncated file means a previous extraction was interrupted;
            // redo it rather than failing every lookup from then on.
            if (!file.exists() || file.length() < MIN_FILE_BYTES) {
                file.delete()
                extractTo(file)
            }
            val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
            val socket = ByteBuffer.allocate(9).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            channel.read(socket, 0)
            socket.flip()
            require(socket.int == MAGIC) { "bad dictionary magic" }
            socket.get() // version
            val count = socket.int
            require(count > 0) { "empty dictionary" }
            val offsetBytes = count.toLong() * 4
            // Map only the offset table; records are read on demand.
            val mapped = channel.map(FileChannel.MapMode.READ_ONLY, 9, offsetBytes)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val blobStart = 9 + offsetBytes
            LocalDictionary(channel, mapped, count, blobStart)
        }.getOrNull()

        private const val MIN_FILE_BYTES = 1024L * 1024

        /**
         * Copies the bundled dictionary out of the jar on first use.
         *
         * Stored uncompressed on purpose: a jar entry is deflated anyway, so the
         * 39 MB table already occupies ~15.6 MB inside the archive. Gzipping it
         * first changed nothing (15.7 MB) and only added a decompression step.
         */
        private fun extractTo(file: File) {
            val stream = LocalDictionary::class.java
                .getResourceAsStream("/dict/ecdict.bin")
                ?: error("dictionary resource missing")
            stream.use { input ->
                val tmp = File(file.parentFile, "ecdict.bin.tmp")
                tmp.outputStream().use { out -> input.copyTo(out, 1 shl 16) }
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }
        }
    }
}
