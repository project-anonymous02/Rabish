/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONObject
import java.io.File

/** Embedded CPython 3 runtime. Python code is loaded from the selected project workspace. */
internal object RabishPythonRuntime {
    data class Result(
        val stdout: String,
        val stderr: String,
        val elapsedMillis: Long,
        val timedOut: Boolean,
        val downloadedAssets: Map<String, ByteArray>,
    ) {
        val succeeded: Boolean get() = stderr.isBlank() && !timedOut
        fun formatted(): String = buildString {
            appendLine("[Python 3.11 · ${elapsedMillis} ms]")
            if (stdout.isNotBlank()) appendLine(stdout.trimEnd())
            if (stderr.isNotBlank()) appendLine("stderr:").appendLine(stderr.trimEnd())
            if (timedOut) appendLine("Execution stopped: Python time limit exceeded.")
            if (stdout.isBlank() && stderr.isBlank() && !timedOut) appendLine("Execution completed (no output).")
        }.take(MAX_OUTPUT_CHARS)
    }

    /** Serialize access to Chaquopy's process-wide interpreter and bound project input/output. */
    @Synchronized
    fun execute(
        context: Context,
        tool: RabishToolsStore.Tool,
        entryFile: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    ): Result {
        require(entryFile.endsWith(".py", ignoreCase = true)) { "Pilih file .py untuk runtime Python." }
        require(timeoutMillis in 100L..MAX_TIMEOUT_MS) { "Timeout harus berada di antara 100 ms dan 10 detik." }
        val source = tool.files[entryFile] ?: error("File Python tidak ditemukan: $entryFile")
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) { "Python source melebihi batas 256 KB." }
        val totalBytes = tool.files.values.sumOf { it.toByteArray(Charsets.UTF_8).size } +
            tool.binaryFiles.values.sumOf { it.size }
        require(totalBytes <= MAX_PROJECT_BYTES) { "Project melebihi batas runtime 64 MB." }

        val root = File(context.cacheDir, "rabish-python/${tool.id}")
        check(root.deleteRecursively() || !root.exists()) { "Workspace Python lama tidak dapat dibersihkan." }
        check(root.mkdirs()) { "Workspace Python tidak dapat dibuat." }
        val assets = File(root, "assets")
        check(assets.mkdirs())

        (tool.files.keys + tool.binaryFiles.keys).forEach { path ->
            require(isSafeRelativePath(path)) { "Path project tidak valid: $path" }
            val target = File(root, path)
            check(target.canonicalPath.startsWith(root.canonicalPath + File.separator))
            target.parentFile?.mkdirs()
            val text = tool.files[path]
            if (text != null) target.writeText(text, Charsets.UTF_8)
            else target.writeBytes(tool.binaryFiles.getValue(path))
        }
        val script = File(root, entryFile)
        check(script.isFile && script.readText(Charsets.UTF_8) == source)

        val started = System.nanoTime()
        val raw = try {
            if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
            val py = Python.getInstance()
            // Load the packaged bridge before adding the project path, so project files cannot shadow it.
            py.getModule("rabish_runtime").callAttr("run_file", script.absolutePath, assets.absolutePath, timeoutMillis.toInt()).toString()
        } catch (failure: Exception) {
            return Result(
                stdout = "",
                stderr = (failure.message ?: failure.javaClass.simpleName).take(MAX_ERROR_CHARS),
                elapsedMillis = (System.nanoTime() - started) / 1_000_000,
                timedOut = false,
                downloadedAssets = emptyMap(),
            )
        }

        val json = JSONObject(raw)
        val downloaded = assets.walkTopDown().filter { it.isFile }.associate { file ->
            file.relativeTo(root).invariantSeparatorsPath to file.readBytes()
        }
        return Result(
            stdout = json.optString("stdout").take(MAX_OUTPUT_CHARS),
            stderr = json.optString("stderr").take(MAX_ERROR_CHARS),
            elapsedMillis = json.optLong("elapsed_ms", (System.nanoTime() - started) / 1_000_000),
            timedOut = json.optBoolean("timed_out"),
            downloadedAssets = downloaded,
        )
    }

    private fun isSafeRelativePath(path: String): Boolean = path.isNotBlank() &&
        !path.startsWith("/") && !path.startsWith("\\") && !path.contains('\\') &&
        '\u0000' !in path && !path.contains(':') &&
        path.split('/').none { it.isBlank() || it == "." || it == ".." }

    private const val DEFAULT_TIMEOUT_MS = 3_000L
    private const val MAX_TIMEOUT_MS = 10_000L
    private const val MAX_PROJECT_BYTES = 64 * 1024 * 1024
    private const val MAX_SOURCE_BYTES = 256 * 1024
    private const val MAX_OUTPUT_CHARS = 32 * 1024
    private const val MAX_ERROR_CHARS = 4 * 1024
}
