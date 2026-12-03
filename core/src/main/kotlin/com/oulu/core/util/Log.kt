package com.oulu.core.util

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Application log.
 *
 * A native image built with `--no-fallback` has no attached console, so
 * `println` output disappears. Everything worth keeping goes to a file under
 * the app data directory, and the most recent lines are kept in memory so the
 * settings screen can show them without touching the disk.
 *
 * Deliberately dependency-free: SLF4J has no provider in this build, and adding
 * a logging framework to a native image costs extra reachability metadata.
 */
object Log {

    private val stamp = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    /** Ring buffer of recent lines, newest last, for the in-app log view. */
    private const val KEEP = 500
    private val recent = ArrayDeque<String>(KEEP)

    @Volatile
    private var file: Path? = null

    @Volatile
    private var minLevel: Level = Level.INFO

    enum class Level(val label: String) {
        DEBUG("D"),
        INFO("I"),
        WARN("W"),
        ERROR("E"),
    }

    /**
     * Points the log at [path] and enables debug output when [debug] is set.
     * Called once at startup, before anything worth logging happens.
     */
    fun init(path: Path, debug: Boolean = false) {
        minLevel = if (debug) Level.DEBUG else Level.INFO
        runCatching {
            Files.createDirectories(path.parent)
            // Rotate once so a long-running install cannot grow the file forever.
            if (Files.exists(path) && Files.size(path) > MAX_BYTES) {
                Files.move(
                    path,
                    path.resolveSibling(path.fileName.toString() + ".1"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
            file = path
        }
        info("Log", "logging to $path level=${minLevel.label}")
    }

    fun debug(tag: String, message: String) = write(Level.DEBUG, tag, message, null)

    fun info(tag: String, message: String) = write(Level.INFO, tag, message, null)

    fun warn(tag: String, message: String, error: Throwable? = null) =
        write(Level.WARN, tag, message, error)

    fun error(tag: String, message: String, error: Throwable? = null) =
        write(Level.ERROR, tag, message, error)

    /** Last [count] lines, oldest first. */
    fun tail(count: Int = 200): List<String> = synchronized(recent) {
        recent.toList().takeLast(count)
    }

    private fun write(level: Level, tag: String, message: String, error: Throwable?) {
        if (level.ordinal < minLevel.ordinal) return
        val line = buildString {
            append(LocalDateTime.now().format(stamp))
            append(' ')
            append(level.label)
            append(" [")
            append(tag)
            append("] ")
            append(message)
            error?.let {
                append(" | ")
                append(it::class.simpleName)
                append(": ")
                append(it.message)
            }
        }

        synchronized(recent) {
            recent.addLast(line)
            while (recent.size > KEEP) recent.removeFirst()
        }

        file?.let { path ->
            runCatching {
                Files.writeString(
                    path,
                    line + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                )
                if (error != null) {
                    val sw = StringWriter()
                    error.printStackTrace(PrintWriter(sw))
                    Files.writeString(path, sw.toString(), StandardOpenOption.APPEND)
                }
            }
        }
    }

    private const val MAX_BYTES = 2L * 1024 * 1024
}
