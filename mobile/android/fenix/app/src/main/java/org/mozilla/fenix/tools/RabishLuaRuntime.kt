/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.luaj.vm2.Globals
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.DebugLib
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jme.JmePlatform
import java.io.File
import java.io.StringReader
import java.util.concurrent.TimeUnit

/** Lua 5.2-compatible interpreter with Java, filesystem and debug APIs withheld from scripts. */
internal object RabishLuaRuntime {
    data class Result(val stdout: String, val stderr: String, val elapsedMillis: Long, val timedOut: Boolean) {
        val succeeded: Boolean get() = stderr.isBlank() && !timedOut
        fun formatted(): String = buildString {
            appendLine("[LuaJ · ${elapsedMillis} ms]")
            if (stdout.isNotBlank()) appendLine(stdout.trimEnd())
            if (stderr.isNotBlank()) appendLine("stderr:").appendLine(stderr.trimEnd())
            if (timedOut) appendLine("Lua execution stopped: time limit exceeded.")
            if (stdout.isBlank() && stderr.isBlank() && !timedOut) appendLine("Execution completed (no output).")
        }.take(MAX_OUTPUT_CHARS)
    }

    fun execute(source: String, assetsDirectory: File, timeoutMillis: Long = DEFAULT_TIMEOUT_MS): Result {
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) { "Lua source melebihi batas 256 KB." }
        require(timeoutMillis in 100L..MAX_TIMEOUT_MS) { "Timeout harus berada di antara 100 ms dan 10 detik." }
        val started = System.nanoTime()
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val output = BoundedOutput(MAX_OUTPUT_CHARS)
        var timedOut = false
        var error = ""
        try {
            val globals: Globals = JmePlatform.standardGlobals()
            globals.load(DeadlineDebugLib(deadline))
            // JME globals do not include luajava. Remove file/process/package and debug access too.
            listOf("debug", "io", "os", "package", "require", "dofile", "loadfile").forEach {
                globals.set(it, LuaValue.NIL)
            }
            globals.set("print", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs {
                    output.append((1..args.narg()).joinToString("\t") { args.arg(it).tojstring() })
                    return LuaValue.NONE
                }
            })
            globals.set("download", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs {
                    val url = args.arg(1).checkjstring()
                    val filename = args.arg(2).optjstring(null)
                    val sha256 = args.arg(3).optjstring(null)
                    return LuaValue.valueOf(RabishAssetDownloader.download(url, assetsDirectory, filename, sha256))
                }
            })
            globals.set("assetPath", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs {
                    val name = args.arg(1).checkjstring()
                    require(name.isNotBlank() && !name.contains("..") && !name.contains('/') && !name.contains('\\')) {
                        "assetPath accepts a single filename."
                    }
                    val root = assetsDirectory.canonicalFile
                    val target = File(root, name).canonicalFile
                    check(target.parentFile == root) { "Asset path escapes the project assets directory." }
                    return LuaValue.valueOf(target.absolutePath)
                }
            })
            globals.load(StringReader(source), "main.lua").call()
        } catch (failure: Throwable) {
            timedOut = generateSequence(failure) { it.cause }.any { it is LuaDeadlineExceeded }
            error = (failure.message ?: failure.javaClass.simpleName).take(MAX_ERROR_CHARS)
        }
        return Result(output.value(), error, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), timedOut)
    }

    private class DeadlineDebugLib(private val deadlineNanos: Long) : DebugLib() {
        override fun onInstruction(pc: Int, v: Varargs, top: Int) {
            if (Thread.currentThread().isInterrupted || System.nanoTime() >= deadlineNanos) {
                throw LuaDeadlineExceeded()
            }
            super.onInstruction(pc, v, top)
        }
    }

    private class LuaDeadlineExceeded : Error("Lua execution time limit exceeded.")

    private class BoundedOutput(private val limit: Int) {
        private val buffer = StringBuilder()
        @Synchronized fun append(line: String) {
            if (buffer.length < limit) buffer.append(line.take(limit - buffer.length)).append('\n')
        }
        @Synchronized fun value(): String = buffer.toString()
    }

    private const val DEFAULT_TIMEOUT_MS = 3_000L
    private const val MAX_TIMEOUT_MS = 10_000L
    private const val MAX_SOURCE_BYTES = 256 * 1024
    private const val MAX_OUTPUT_CHARS = 32 * 1024
    private const val MAX_ERROR_CHARS = 4 * 1024
}
