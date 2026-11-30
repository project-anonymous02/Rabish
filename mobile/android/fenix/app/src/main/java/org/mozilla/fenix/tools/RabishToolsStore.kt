/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Private bounded project storage. Source is data only; no user code is evaluated. */
internal class RabishToolsStore(context: Context) {
    private val root = File(context.applicationContext.filesDir, "rabish-tools").apply { mkdirs() }

    data class Tool(
        val id: String,
        val name: String,
        val description: String,
        val files: Map<String, String>,
        val entry: String = "index.html",
        val binaryFiles: Map<String, ByteArray> = emptyMap(),
        val fileNames: List<String> = (files.keys + binaryFiles.keys).distinct(),
    )

    // List only metadata and file names. Source contents are loaded only when a tool is opened.
    fun list(): List<Tool> = root.listFiles().orEmpty().filter { it.isDirectory }
        .mapNotNull { read(it, loadContents = false) }
        .sortedBy { it.name.lowercase() }

    fun create(name: String, description: String): Tool {
        require(name.isNotBlank()) { "Nama tools wajib diisi." }
        return Tool(UUID.randomUUID().toString(), name.trim().take(60), description.trim().take(240), defaults()).also(::save)
    }

    fun get(id: String) = read(directory(id))

    fun save(tool: Tool) {
        val allPaths = tool.files.keys + tool.binaryFiles.keys
        require(allPaths.isNotEmpty() && allPaths.size <= MAX_FILES && allPaths.distinct().size == allPaths.size) {
            "Project harus memiliki 1-$MAX_FILES file dengan path unik."
        }
        var total = 0L
        tool.files.forEach { (path, content) -> validatePath(path); total += content.toByteArray(Charsets.UTF_8).size }
        tool.binaryFiles.forEach { (path, bytes) -> validatePath(path); total += bytes.size }
        require(total <= MAX_BYTES.toLong()) { "Ukuran project melebihi batas 64 MB." }
        require(tool.entry in tool.files) { "Entry file tidak ditemukan." }
        val dir = directory(tool.id)
        if (!dir.exists()) {
            val existing = root.listFiles().orEmpty().count { it.isDirectory && !it.name.startsWith(".") }
            require(existing < MAX_TOOLS) { "Maksimal $MAX_TOOLS tools." }
        }

        // Build a complete replacement beside the current project, then swap directories.
        // This prevents removed files from lingering and avoids half-written projects if I/O fails.
        val staging = File(root, ".save-" + UUID.randomUUID())
        val backup = File(root, ".backup-" + UUID.randomUUID())
        var committed = false
        try {
            check(staging.mkdirs())
            tool.files.forEach { (path, content) ->
                val target = File(staging, path)
                check(target.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                target.parentFile?.mkdirs()
                target.writeText(content, Charsets.UTF_8)
            }
            tool.binaryFiles.forEach { (path, bytes) ->
                val target = File(staging, path)
                check(target.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            File(staging, MANIFEST).writeText(
                JSONObject().put("schemaVersion", 1).put("id", tool.id).put("name", tool.name)
                    .put("description", tool.description).put("entry", tool.entry).toString(2),
                Charsets.UTF_8,
            )

            if (dir.exists()) check(dir.renameTo(backup)) { "Project lama tidak dapat diamankan." }
            if (!staging.renameTo(dir)) {
                if (backup.exists()) check(backup.renameTo(dir)) { "Project lama gagal dipulihkan." }
                error("Project baru tidak dapat dipasang.")
            }
            committed = true
        } finally {
            staging.deleteRecursively()
            if (committed) backup.deleteRecursively()
            else if (backup.exists() && !dir.exists()) backup.renameTo(dir)
        }
    }

    fun duplicate(id: String): Tool {
        val source = get(id) ?: error("Tools tidak ditemukan.")
        return source.copy(id = UUID.randomUUID().toString(), name = (source.name + " Copy").take(60)).also(::save)
    }

    fun delete(id: String) {
        val dir = directory(id)
        require(dir.canonicalFile.parentFile == root.canonicalFile)
        if (dir.exists()) check(dir.deleteRecursively())
    }

    fun importZip(input: InputStream): Tool {
        val temp = File(root, ".import-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            var bytes = 0L
            var count = 0
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    validatePath(entry.name, allowManifest = true)
                    require(++count <= MAX_FILES) { "Arsip berisi terlalu banyak file." }
                    val file = File(temp, entry.name)
                    require(!file.exists()) { "Arsip memiliki path duplikat." }
                    check(file.canonicalPath.startsWith(temp.canonicalPath + File.separator))
                    file.parentFile?.mkdirs()
                    file.outputStream().use { out ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            bytes += n
                            require(bytes <= MAX_BYTES.toLong()) { "Arsip melebihi batas 64 MB." }
                            out.write(buffer, 0, n)
                        }
                    }
                }
            }
            val manifest = File(temp, MANIFEST)
            require(manifest.isFile) { "manifest.json tidak ditemukan." }
            val json = JSONObject(manifest.readText())
            require(json.optInt("schemaVersion") == 1) { "Versi manifest tidak didukung." }
            val textFiles = linkedMapOf<String, String>()
            val binaryFiles = linkedMapOf<String, ByteArray>()
            temp.walkTopDown().filter { it.isFile && it.name != MANIFEST }.forEach { file ->
                val path = file.relativeTo(temp).invariantSeparatorsPath
                val bytes = file.readBytes()
                val text = if (isBinaryPayload(path, bytes)) null else decodeUtf8(bytes)
                if (text != null) textFiles[path] = text else binaryFiles[path] = bytes
            }
            val imported = Tool(UUID.randomUUID().toString(), json.optString("name", "Imported Tool").take(60),
                json.optString("description", "").take(240), textFiles, json.optString("entry", "index.html"), binaryFiles)
            save(imported)
            return imported
        } finally { temp.deleteRecursively() }
    }

    fun exportZip(id: String, output: OutputStream) {
        val tool = get(id) ?: error("Tools tidak ditemukan.")
        ZipOutputStream(output).use { zip ->
            val manifest = JSONObject().put("schemaVersion", 1).put("id", tool.id).put("name", tool.name)
                .put("description", tool.description).put("entry", tool.entry)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toString(2).toByteArray())
            zip.closeEntry()
            tool.files.forEach { (path, content) ->
                zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            tool.binaryFiles.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
            }
        }
    }

    private fun read(dir: File, loadContents: Boolean = true): Tool? = runCatching {
        val json = JSONObject(File(dir, MANIFEST).readText())
        val id = json.getString("id")
        require(id == dir.name)
        val paths = dir.walkTopDown().filter { it.isFile && it.name != MANIFEST }.map {
            it.relativeTo(dir).invariantSeparatorsPath.also { validatePath(it) }
        }.toList()
        require(paths.size <= MAX_FILES) { "Project berisi terlalu banyak file." }
        require(paths.sumOf { File(dir, it).length() } <= MAX_BYTES.toLong()) { "Project melebihi batas 64 MB." }
        val files = linkedMapOf<String, String>()
        val binaryFiles = linkedMapOf<String, ByteArray>()
        if (loadContents) paths.forEach { path ->
            val bytes = File(dir, path).readBytes()
            val text = if (isBinaryPayload(path, bytes)) null else decodeUtf8(bytes)
            if (text != null) files[path] = text else binaryFiles[path] = bytes
        }
        Tool(id, json.optString("name", "Untitled"), json.optString("description", ""), files,
            json.optString("entry", "index.html"), binaryFiles, paths)
    }.getOrNull()

    fun importFiles(id: String, incoming: Map<String, ByteArray>): Tool {
        require(incoming.isNotEmpty() && incoming.size <= MAX_FILES) { "Pilih 1-$MAX_FILES file." }
        val current = get(id) ?: error("Tools tidak ditemukan.")
        val textFiles = current.files.toMutableMap()
        val binaryFiles = current.binaryFiles.toMutableMap()
        incoming.forEach { (rawName, bytes) ->
            val safeName = rawName.replace('\\', '/').substringAfterLast('/').trim()
            validatePath(safeName)
            require(bytes.size <= MAX_BYTES) { "File $safeName terlalu besar." }
            val text = if (isBinaryPayload(safeName, bytes)) null else decodeUtf8(bytes)
            val path = if (text == null) "assets/$safeName" else safeName
            validatePath(path)
            if (text != null && path == safeName) {
                textFiles[path] = text
                binaryFiles.remove(path)
            } else {
                binaryFiles[path] = bytes
                textFiles.remove(path)
            }
        }
        return current.copy(
            files = textFiles,
            binaryFiles = binaryFiles,
            fileNames = (textFiles.keys + binaryFiles.keys).distinct(),
        ).also(::save)
    }

    private fun decodeUtf8(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()?.takeIf { '\u0000' !in it }

    private fun isBinaryPayload(path: String, bytes: ByteArray): Boolean {
        if (path.substringAfterLast('.', "").lowercase() in setOf(
                "so", "dll", "exe", "jar", "class", "dex", "apk", "aab", "zip", "7z", "rar", "gz", "xz",
                "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "pdf", "mp3", "mp4", "m4a", "wav",
                "ogg", "flac", "ttf", "otf", "woff", "woff2", "wasm", "bin", "dat", "db", "sqlite",
            )) return true
        fun startsWith(vararg signature: Int): Boolean = bytes.size >= signature.size &&
            signature.indices.all { (bytes[it].toInt() and 0xff) == signature[it] }
        if (startsWith(0x7f, 0x45, 0x4c, 0x46) || startsWith(0x89, 0x50, 0x4e, 0x47) ||
            startsWith(0xff, 0xd8, 0xff) || startsWith(0x47, 0x49, 0x46, 0x38) ||
            startsWith(0x50, 0x4b, 0x03, 0x04) || startsWith(0x00, 0x61, 0x73, 0x6d) ||
            startsWith(0x53, 0x51, 0x4c, 0x69, 0x74, 0x65)) return true
        val sampleSize = minOf(bytes.size, 4096)
        if (sampleSize == 0) return false
        val controlBytes = (0 until sampleSize).count { index ->
            val value = bytes[index].toInt() and 0xff
            value < 0x20 && value !in setOf(0x08, 0x09, 0x0a, 0x0c, 0x0d)
        }
        return controlBytes * 50 > sampleSize
    }

    private fun directory(id: String): File {
        require(id.matches(Regex("[a-fA-F0-9-]{36}"))) { "ID tools tidak valid." }
        return File(root, id)
    }

    private fun validatePath(path: String, allowManifest: Boolean = false) {
        require(path.isNotBlank() && path.length <= 180 && !path.startsWith("/") &&
            !path.startsWith(92.toChar().toString()) && !path.contains(':')) { "Path file tidak valid." }
        require(path.replace(92.toChar(), '/').split('/').none { it.isBlank() || it == "." || it == ".." }) {
            "Path traversal tidak diizinkan."
        }
        require(allowManifest || path != MANIFEST) { "manifest.json dikelola Rabish." }
    }

    private fun defaults() = linkedMapOf(
        "index.html" to """<!doctype html>
<html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Rabish Tool</title><link rel="stylesheet" href="style.css"></head>
<body><main><h1>Tool baru</h1><p>Mulai bangun tool kamu di Rabish.</p></main></body></html>
""",
        "style.css" to "body { font-family: sans-serif; padding: 24px; }\nmain { max-width: 480px; margin: auto; }\n",
        "main.js" to "// JavaScript runtime tersedia di Console.\n",
        "main.py" to "print(\"Hello from Rabish Python!\")\n",
        "main.sql" to "CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT);\nINSERT INTO items(name) VALUES ('Rabish'), ('Tools');\nSELECT * FROM items;\n",
        "main.lua" to "print('Hello from Rabish Lua!')\n",
    )

    companion object {
        private const val MANIFEST = "manifest.json"
        private const val MAX_FILES = 32
        private const val MAX_BYTES = 64 * 1024 * 1024
        private const val MAX_TOOLS = 100
    }
}
