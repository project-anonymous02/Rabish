/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Bounded, in-process JavaScript engine for standalone .js tools (not the WebView preview). */
internal object RabishJavaScriptRuntime {
    data class Result(
        val stdout: String,
        val stderr: String,
        val elapsedMillis: Long,
        val timedOut: Boolean = false,
    ) {
        val succeeded: Boolean get() = stderr.isEmpty() && !timedOut
        fun formatted(): String = buildString {
            appendLine("[JavaScript · ${elapsedMillis} ms]")
            if (stdout.isNotBlank()) appendLine(stdout.trimEnd())
            if (stderr.isNotBlank()) appendLine("stderr:").appendLine(stderr.trimEnd())
            if (timedOut) appendLine("Execution stopped: time limit exceeded.")
            if (stdout.isBlank() && stderr.isBlank() && !timedOut) appendLine("Execution completed (no output).")
        }.take(MAX_OUTPUT_CHARS)
    }

    fun execute(source: String, assetsDirectory: File, timeoutMillis: Long = DEFAULT_TIMEOUT_MS): Result {
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) {
            "Source JavaScript melebihi batas 256 KB."
        }
        require(timeoutMillis in 100L..MAX_TIMEOUT_MS) { "Timeout harus berada di antara 100 ms dan 10 detik." }

        val started = System.nanoTime()
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val output = BoundedOutput(MAX_OUTPUT_CHARS)
        var timedOut = false
        var error = ""

        try {
            DeadlineContextFactory(deadline).call { cx ->
                val scope = cx.initSafeStandardObjects()
                installOutput(scope, output, assetsDirectory)
                cx.evaluateString(scope, source, "rabish-tool.js", 1, null)
            }
        } catch (failure: ExecutionDeadlineExceeded) {
            timedOut = true
            error = failure.message.orEmpty().take(MAX_ERROR_CHARS)
        } catch (failure: Exception) {
            error = (failure.message ?: failure.javaClass.simpleName).take(MAX_ERROR_CHARS)
        }

        return Result(
            stdout = output.value(),
            stderr = error,
            elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
            timedOut = timedOut,
        )
    }

    private fun installOutput(scope: Scriptable, output: BoundedOutput, assetsDirectory: File) {
        fun logger(label: String) = object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any? {
                output.append(args.joinToString(" ") { Context.toString(it) }, label)
                return Context.getUndefinedValue()
            }
        }

        val console = cxObject(scope)
        ScriptableObject.putProperty(console, "log", logger(""))
        ScriptableObject.putProperty(console, "info", logger(""))
        ScriptableObject.putProperty(console, "warn", logger("WARN"))
        ScriptableObject.putProperty(console, "error", logger("ERROR"))
        ScriptableObject.putProperty(scope, "console", console)
        ScriptableObject.putProperty(scope, "print", logger(""))
        ScriptableObject.putProperty(scope, "download", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any? {
                require(args.isNotEmpty()) { "download(url, filename?, sha256?) requires a URL." }
                val url = Context.toString(args[0])
                val filename = args.getOrNull(1)?.let { Context.toString(it) }
                val sha256 = args.getOrNull(2)?.let { Context.toString(it) }
                return RabishAssetDownloader.download(url, assetsDirectory, filename, sha256)
            }
        })
        ScriptableObject.putProperty(scope, "assetPath", object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any? {
                require(args.isNotEmpty()) { "assetPath(filename) requires a filename." }
                val name = Context.toString(args[0])
                require(name.isNotBlank() && !name.contains("..") && !name.contains('/') && !name.contains('\\')) {
                    "assetPath accepts a single filename."
                }
                val root = assetsDirectory.canonicalFile
                val target = File(root, name).canonicalFile
                check(target.parentFile == root) { "Asset path escapes the project assets directory." }
                return target.absolutePath
            }
        })
    }

    private fun cxObject(scope: Scriptable): Scriptable = ScriptableObject.getTopLevelScope(scope).let {
        org.mozilla.javascript.NativeObject().apply { parentScope = it; prototype = ScriptableObject.getObjectPrototype(it) }
    }

    private class DeadlineContextFactory(private val deadlineNanos: Long) : ContextFactory() {
        override fun makeContext(): Context = super.makeContext().apply {
            optimizationLevel = -1 // Interpreter mode enables instruction-budget callbacks.
            languageVersion = Context.VERSION_ES6
            instructionObserverThreshold = INSTRUCTION_CHECK_INTERVAL
            classShutter = ClassShutter { false } // No Java package/class access from user scripts.
        }

        override fun observeInstructionCount(context: Context, instructionCount: Int) {
            if (Thread.currentThread().isInterrupted || System.nanoTime() >= deadlineNanos) {
                throw ExecutionDeadlineExceeded()
            }
        }
    }

    private class ExecutionDeadlineExceeded : Error("Execution time limit exceeded.")

    private class BoundedOutput(private val limit: Int) {
        private val buffer = StringBuilder()
        @Synchronized fun append(message: String, label: String) {
            if (buffer.length >= limit) return
            val line = (if (label.isEmpty()) "" else "[$label] ") + message + "\n"
            buffer.append(line.take(limit - buffer.length))
        }
        @Synchronized fun value(): String = buffer.toString()
    }

    private const val DEFAULT_TIMEOUT_MS = 3_000L
    private const val MAX_TIMEOUT_MS = 10_000L
    private const val MAX_SOURCE_BYTES = 256 * 1024
    private const val MAX_OUTPUT_CHARS = 32 * 1024
    private const val MAX_ERROR_CHARS = 4 * 1024
    private const val INSTRUCTION_CHECK_INTERVAL = 10_000
}
