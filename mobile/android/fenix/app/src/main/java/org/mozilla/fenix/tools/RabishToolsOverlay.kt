/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.roundToInt

private enum class PanelPage { LIST, EDITOR }
private enum class EditorTab { CODE, PREVIEW, CONSOLE }

/** Native overlay for editing projects and running web previews in an isolated WebView context. */
@Composable
internal fun RabishToolsOverlay() {
    val context = LocalContext.current
    val store = remember { RabishToolsStore(context) }
    val scope = rememberCoroutineScope()
    var tools by remember { mutableStateOf(emptyList<RabishToolsStore.Tool>()) }
    var page by remember { mutableStateOf(PanelPage.LIST) }
    var tab by remember { mutableStateOf(EditorTab.CODE) }
    var selected by remember { mutableStateOf<RabishToolsStore.Tool?>(null) }
    var activeTool by remember { mutableStateOf<RabishToolsStore.Tool?>(null) }
    var toolWindowMinimized by remember { mutableStateOf(false) }
    var toolWindowDragX by remember { mutableFloatStateOf(0f) }
    var toolWindowDragY by remember { mutableFloatStateOf(0f) }
    var selectedFile by remember { mutableStateOf("index.html") }
    var expanded by remember { mutableStateOf(false) }
    var minimized by remember { mutableStateOf(false) }
    var createDialog by remember { mutableStateOf(false) }
    var newFileDialog by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Tools siap. JavaScript dapat dijalankan melalui Console.") }
    var consoleOutput by remember { mutableStateOf("Belum ada eksekusi.") }
    var isExecuting by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    suspend fun refreshTools() {
        tools = withContext(Dispatchers.IO) { store.list() }
    }
    LaunchedEffect(Unit) { refreshTools() }
    fun launchPreview(tool: RabishToolsStore.Tool) {
        scope.launch {
            activeTool = withContext(Dispatchers.IO) { store.get(tool.id) }
            toolWindowMinimized = false
            toolWindowDragX = 0f
            toolWindowDragY = 0f
        }
    }

    fun runJavaScript(tool: RabishToolsStore.Tool) {
        val candidate = selectedFile.takeIf { it.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("js", "mjs", "cjs") } ?: "main.js"
        val source = tool.files[candidate]
        if (source == null) {
            consoleOutput = "File JavaScript tidak ditemukan. Buat main.js atau pilih file .js."
            tab = EditorTab.CONSOLE
            return
        }
        scope.launch {
            isExecuting = true
            tab = EditorTab.CONSOLE
            consoleOutput = "Menjalankan $candidate..."
            val result = runCatching {
                withContext(RabishToolsCpuBudget.dispatcher) {
                    val runtimeRoot = File(context.cacheDir, "rabish-js/${tool.id}")
                    val assetsDir = File(runtimeRoot, "assets")
                    assetsDir.deleteRecursively()
                    check(assetsDir.mkdirs())
                    tool.binaryFiles.filterKeys { it.startsWith("assets/") }.forEach { (path, bytes) ->
                        val target = File(runtimeRoot, path)
                        check(target.canonicalPath.startsWith(runtimeRoot.canonicalPath + File.separator))
                        target.parentFile?.mkdirs()
                        target.writeBytes(bytes)
                    }
                    RabishJavaScriptRuntime.execute(source, assetsDir)
                }
            }
            var assetPersistenceError: String? = null
            var savedAssetCount = 0
            if (result.isSuccess) {
                val runtimeRoot = File(context.cacheDir, "rabish-js/${tool.id}")
                val assets = File(runtimeRoot, "assets")
                val downloaded = assets.walkTopDown().filter { it.isFile }.associate { file ->
                    "assets/${file.relativeTo(assets).invariantSeparatorsPath}" to file.readBytes()
                }
                savedAssetCount = downloaded.size
                if (downloaded.isNotEmpty()) {
                    val persisted = runCatching {
                        withContext(Dispatchers.IO) {
                            val merged = tool.binaryFiles + downloaded
                            store.save(tool.copy(binaryFiles = merged, fileNames = (tool.files.keys + merged.keys).distinct()))
                            store.get(tool.id)?.let { selected = it }
                        }
                    }
                    assetPersistenceError = persisted.exceptionOrNull()?.message
                }
            }
            consoleOutput = result.fold({ it.formatted() }, { "Runtime error: ${it.message}" })
            status = when {
                result.isFailure -> "JavaScript gagal: ${result.exceptionOrNull()?.message}"
                !result.getOrThrow().succeeded -> "JavaScript berhenti dengan error atau batas waktu."
                assetPersistenceError != null -> "JavaScript selesai, tetapi asset gagal disimpan: $assetPersistenceError"
                savedAssetCount > 0 -> "JavaScript selesai. $savedAssetCount asset disimpan otomatis."
                else -> "JavaScript selesai."
            }
            isExecuting = false
        }
    }

    fun runPythonScript(tool: RabishToolsStore.Tool) {
        val candidate = selectedFile.takeIf { it.endsWith(".py", ignoreCase = true) } ?: "main.py"
        if (candidate !in tool.files) {
            consoleOutput = "File Python tidak ditemukan. Buat main.py atau pilih file .py."
            tab = EditorTab.CONSOLE
            return
        }
        scope.launch {
            isExecuting = true
            tab = EditorTab.CONSOLE
            consoleOutput = "Menjalankan $candidate dengan Python 3.11..."
            val result = runCatching {
                withContext(RabishToolsCpuBudget.dispatcher) {
                    RabishPythonRuntime.execute(context, tool, candidate)
                }
            }
            var assetPersistenceError: String? = null
            if (result.isSuccess && result.getOrThrow().downloadedAssets.isNotEmpty()) {
                val persisted = runCatching {
                    withContext(Dispatchers.IO) {
                        val mergedAssets = tool.binaryFiles + result.getOrThrow().downloadedAssets
                        store.save(tool.copy(binaryFiles = mergedAssets, fileNames = (tool.files.keys + mergedAssets.keys).distinct()))
                        store.get(tool.id)?.let { selected = it }
                    }
                }
                assetPersistenceError = persisted.exceptionOrNull()?.message
            }
            consoleOutput = result.fold({ it.formatted() }, { "Python runtime error: ${it.message}" })
            status = when {
                result.isFailure -> "Python gagal: ${result.exceptionOrNull()?.message}"
                !result.getOrThrow().succeeded -> "Python berhenti dengan error atau batas waktu."
                assetPersistenceError != null -> "Python selesai, tetapi asset gagal disimpan: $assetPersistenceError"
                result.getOrThrow().downloadedAssets.isNotEmpty() -> "Python selesai. ${result.getOrThrow().downloadedAssets.size} asset disimpan otomatis."
                else -> "Python selesai."
            }
            isExecuting = false
        }
    }

    fun runLuaScript(tool: RabishToolsStore.Tool) {
        val candidate = selectedFile.takeIf { it.endsWith(".lua", ignoreCase = true) } ?: "main.lua"
        val source = tool.files[candidate]
        if (source == null) {
            consoleOutput = "File Lua tidak ditemukan. Buat main.lua atau pilih file .lua."
            tab = EditorTab.CONSOLE
            return
        }
        scope.launch {
            isExecuting = true
            tab = EditorTab.CONSOLE
            consoleOutput = "Menjalankan $candidate dengan LuaJ..."
            val result = runCatching {
                withContext(RabishToolsCpuBudget.dispatcher) {
                    val runtimeRoot = File(context.cacheDir, "rabish-lua/${tool.id}")
                    val assetsDir = File(runtimeRoot, "assets")
                    assetsDir.deleteRecursively()
                    check(assetsDir.mkdirs())
                    tool.binaryFiles.filterKeys { it.startsWith("assets/") }.forEach { (path, bytes) ->
                        val target = File(runtimeRoot, path)
                        check(target.canonicalPath.startsWith(runtimeRoot.canonicalPath + File.separator))
                        target.parentFile?.mkdirs()
                        target.writeBytes(bytes)
                    }
                    RabishLuaRuntime.execute(source, assetsDir)
                }
            }
            var assetPersistenceError: String? = null
            var savedAssetCount = 0
            if (result.isSuccess) {
                val runtimeRoot = File(context.cacheDir, "rabish-lua/${tool.id}")
                val assets = File(runtimeRoot, "assets")
                val downloaded = assets.walkTopDown().filter { it.isFile }.associate { file ->
                    "assets/${file.relativeTo(assets).invariantSeparatorsPath}" to file.readBytes()
                }
                savedAssetCount = downloaded.size
                if (downloaded.isNotEmpty()) {
                    val persisted = runCatching {
                        withContext(Dispatchers.IO) {
                            val merged = tool.binaryFiles + downloaded
                            store.save(tool.copy(binaryFiles = merged, fileNames = (tool.files.keys + merged.keys).distinct()))
                            store.get(tool.id)?.let { selected = it }
                        }
                    }
                    assetPersistenceError = persisted.exceptionOrNull()?.message
                }
            }
            consoleOutput = result.fold({ it.formatted() }, { "Lua runtime error: ${it.message}" })
            status = when {
                result.isFailure -> "Lua gagal: ${result.exceptionOrNull()?.message}"
                !result.getOrThrow().succeeded -> "Lua berhenti dengan error atau batas waktu."
                assetPersistenceError != null -> "Lua selesai, tetapi asset gagal disimpan: $assetPersistenceError"
                savedAssetCount > 0 -> "Lua selesai. $savedAssetCount asset disimpan otomatis."
                else -> "Lua selesai."
            }
            isExecuting = false
        }
    }

    fun runSqlScript(tool: RabishToolsStore.Tool) {
        val candidate = selectedFile.takeIf { it.endsWith(".sql", ignoreCase = true) } ?: "main.sql"
        val source = tool.files[candidate]
        if (source == null) {
            consoleOutput = "File SQL tidak ditemukan. Buat main.sql atau pilih file .sql."
            tab = EditorTab.CONSOLE
            return
        }
        scope.launch {
            isExecuting = true
            tab = EditorTab.CONSOLE
            consoleOutput = "Menjalankan $candidate dengan SQLite..."
            val result = runCatching {
                withContext(RabishToolsCpuBudget.dispatcher) { RabishSqlRuntime.execute(source) }
            }
            consoleOutput = result.fold({ it.formatted() }, { "SQL runtime error: ${it.message}" })
            status = when {
                result.isFailure -> "SQL gagal: ${result.exceptionOrNull()?.message}"
                !result.getOrThrow().succeeded -> "SQL berhenti dengan error."
                else -> "SQL selesai. Database bersifat in-memory dan akan direset pada eksekusi berikutnya."
            }
            isExecuting = false
        }
    }

    fun openEditor(tool: RabishToolsStore.Tool) {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { store.get(tool.id) }
            if (loaded != null) {
                selected = loaded
                selectedFile = loaded.fileNames.sorted().firstOrNull() ?: loaded.entry
                page = PanelPage.EDITOR
                tab = EditorTab.CODE
                expanded = true
                minimized = false
            } else {
                status = "Tools tidak dapat dibuka."
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { store.importZip(it) }
                        ?: error("File tidak dapat dibuka.")
                }
            }
            status = result.fold({ "Import berhasil: ${it.name}" }, { "Import gagal: ${it.message}" })
            refreshTools()
        }
    }
    val filesImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val tool = selected
        if (uris.isNotEmpty() && tool != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val incoming = linkedMapOf<String, ByteArray>()
                    var totalBytes = 0L
                    uris.forEach { uri ->
                        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                            ?: uri.lastPathSegment?.substringAfterLast('/') ?: "imported.bin"
                        require(name !in incoming) { "Ada dua file dengan nama yang sama: $name." }
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                totalBytes += count
                                require(totalBytes <= 64L * 1024 * 1024) { "Total file impor melebihi 64 MB." }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        } ?: error("File $name tidak dapat dibaca.")
                        incoming[name] = bytes
                    }
                    store.importFiles(tool.id, incoming)
                }
            }
            val imported = result.getOrNull()
            if (imported != null) {
                selected = imported
                selectedFile = imported.fileNames.lastOrNull().orEmpty()
            }
            status = result.fold({ "${uris.size} file berhasil diimpor, termasuk file biner." }, { "Import file gagal: ${it.message}" })
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        val tool = selected
        if (uri != null && tool != null) scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { store.exportZip(tool.id, it) }
                        ?: error("File tujuan tidak dapat dibuka.")
                }
            }
            status = result.fold({ "Export berhasil." }, { "Export gagal: ${it.message}" })
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (!expanded || minimized) {
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 12.dp).size(44.dp)
                    .clickable { expanded = true; minimized = false },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                shadowElevation = 8.dp,
            ) {
                Box(contentAlignment = Alignment.Center) { Text("🪛", fontSize = 22.sp) }
            }
        }
        if (expanded && !minimized) {
            Card(
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 62.dp, end = 10.dp)
                    .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
                    .fillMaxWidth(0.94f).widthIn(max = 520.dp).fillMaxHeight(0.78f),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .pointerInput(Unit) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    dragX += drag.x
                                    dragY += drag.y
                                }
                            }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("🪛  Rabish Tools", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { minimized = true }) { Text("−") }
                        TextButton(onClick = { expanded = false; minimized = false }) { Text("×") }
                    }
                    if (page == PanelPage.LIST) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { createDialog = true }, modifier = Modifier.weight(1f)) { Text("Buat Tools") }
                            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) }) {
                                Text("Import")
                            }
                        }
                        LazyColumn(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            items(tools, key = { it.id }) { tool ->
                                ToolRow(
                                    tool,
                                    onRun = { launchPreview(tool) },
                                    onEdit = { openEditor(tool) },
                                    onDuplicate = {
                                        scope.launch {
                                            val result = runCatching { withContext(Dispatchers.IO) { store.duplicate(tool.id) } }
                                            status = result.fold({ "Duplikat dibuat: ${it.name}" }, { "Gagal: ${it.message}" })
                                            refreshTools()
                                        }
                                    },
                                    onExport = { selected = tool; exportLauncher.launch("${tool.name}.rabish-tool.zip") },
                                    onDelete = {
                                        scope.launch {
                                            val result = runCatching { withContext(Dispatchers.IO) { store.delete(tool.id) } }
                                            status = result.fold({ "Tools dihapus." }, { "Gagal: ${it.message}" })
                                            refreshTools()
                                        }
                                    },
                                )
                            }
                            if (tools.isEmpty()) item {
                                Text("Belum ada tools. Buat tools pertama untuk memulai.",
                                    modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        selected?.let { tool ->
                            EditorScreen(
                                tool, selectedFile, tab, status, consoleOutput, isExecuting,
                                onBack = { page = PanelPage.LIST; scope.launch { refreshTools() } },
                                onFileSelected = { selectedFile = it },
                                onTabSelected = { tab = it },
                                onChanged = { selected = it },
                                onAddFile = { newFileName = ""; newFileDialog = true },
                                onRunScript = { runJavaScript(tool) },
                                onRunPython = { runPythonScript(tool) },
                                onRunSql = { runSqlScript(tool) },
                                onRunLua = { runLuaScript(tool) },
                                onImportFiles = { filesImportLauncher.launch(arrayOf("*/*")) },
                                onSave = {
                                    scope.launch {
                                        val result = runCatching { withContext(Dispatchers.IO) { store.save(tool) } }
                                        status = result.fold({ "Project tersimpan." }, { "Gagal menyimpan: ${it.message}" })
                                        refreshTools()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        activeTool?.let { tool ->
            if (toolWindowMinimized) {
                Surface(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp)
                        .clickable { toolWindowMinimized = false },
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shadowElevation = 8.dp,
                ) {
                    Text(tool.name, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        fontWeight = FontWeight.SemiBold)
                }
            } else {
                Card(
                    modifier = Modifier.align(Alignment.Center).offset {
                        IntOffset(toolWindowDragX.roundToInt(), toolWindowDragY.roundToInt())
                    }.fillMaxWidth(0.9f).widthIn(max = 480.dp).heightIn(min = 180.dp, max = 420.dp),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 18.dp),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        toolWindowDragX += drag.x
                                        toolWindowDragY += drag.y
                                    }
                                }.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tool.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { toolWindowMinimized = true }) { Text("−") }
                            TextButton(onClick = { activeTool = null; toolWindowMinimized = false }) { Text("×") }
                        }
                        StaticToolPreview(tool, Modifier.weight(1f).fillMaxWidth())
                        Text("Preview statis aman · JavaScript dinonaktifkan",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (newFileDialog) AlertDialog(
        onDismissRequest = { newFileDialog = false },
        title = { Text("Tambah File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(newFileName, { newFileName = it.take(180) },
                    label = { Text("Nama file, misalnya engine.py") }, singleLine = true)
                Text("Bisa memakai ekstensi HTML, CSS, JS, Python, C/C++, dan lainnya.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val path = newFileName.trim().replace('\\', '/')
                val segments = path.split('/')
                val valid = path.isNotBlank() && path.length <= 180 && !path.startsWith('/') &&
                    segments.none { it.isBlank() || it == "." || it == ".." } && !path.contains(':')
                val tool = selected
                when {
                    !valid || path == "manifest.json" -> status = "Nama atau path file tidak valid."
                    tool == null -> status = "Tidak ada project aktif."
                    tool.files.size + tool.binaryFiles.size >= 32 -> status = "Maksimal 32 file per tools."
                    path in tool.files || path in tool.binaryFiles -> status = "File sudah ada."
                    else -> {
                        val initial = when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                            "html", "htm" -> "<!doctype html>\n<html><body></body></html>\n"
                            "css" -> "/* Styles */\n"
                            "py" -> "# Python tool source\n"
                            "sql" -> "-- SQLite tool source\n"
                            "lua" -> "-- Lua tool source\n"
                            "c", "h", "cpp", "hpp" -> "// Native source; compilation is not enabled yet.\n"
                            else -> "// New source file\n"
                        }
                        val updatedFiles = tool.files + (path to initial)
                        selected = tool.copy(files = updatedFiles, fileNames = (updatedFiles.keys + tool.binaryFiles.keys).distinct())
                        selectedFile = path
                        newFileName = ""
                        newFileDialog = false
                    }
                }
            }) { Text("Tambah") }
        },
        dismissButton = { TextButton(onClick = { newFileDialog = false }) { Text("Batal") } },
    )

    if (createDialog) AlertDialog(
        onDismissRequest = { createDialog = false },
        title = { Text("Buat Tools") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nama") }, singleLine = true)
                OutlinedTextField(description, { description = it.take(240) }, label = { Text("Fungsi Tools") }, minLines = 2)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    val result = runCatching { withContext(Dispatchers.IO) { store.create(name, description) } }
                    result.onSuccess {
                        createDialog = false
                        name = ""; description = ""
                        refreshTools(); openEditor(it)
                        status = "Project dibuat. Preview berada dalam mode statis aman."
                    }.onFailure { status = it.message ?: "Gagal membuat tools." }
                }
            }) { Text("Buat") }
        },
        dismissButton = { TextButton(onClick = { createDialog = false }) { Text("Batal") } },
    )
}

@Composable
private fun ToolRow(
    tool: RabishToolsStore.Tool,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(tool.name, fontWeight = FontWeight.SemiBold)
            if (tool.description.isNotBlank()) Text(tool.description, style = MaterialTheme.typography.bodySmall)
            Text("${tool.fileNames.size} file · ${tool.fileNames.sorted().joinToString()}", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onRun) { Text("Preview") }
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onDuplicate) { Text("Duplicate") }
            }
            Row {
                TextButton(onClick = onExport) { Text("Export") }
                TextButton(onClick = onDelete) { Text("Hapus") }
            }
        }
    }
}

@Composable
private fun EditorScreen(
    tool: RabishToolsStore.Tool,
    selectedFile: String,
    tab: EditorTab,
    status: String,
    consoleOutput: String,
    isExecuting: Boolean,
    onBack: () -> Unit,
    onFileSelected: (String) -> Unit,
    onTabSelected: (EditorTab) -> Unit,
    onChanged: (RabishToolsStore.Tool) -> Unit,
    onAddFile: () -> Unit,
    onRunScript: () -> Unit,
    onRunPython: () -> Unit,
    onRunSql: () -> Unit,
    onRunLua: () -> Unit,
    onImportFiles: () -> Unit,
    onSave: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Tools") }
            Text(tool.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onSave) { Text("Simpan") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            EditorTab.values().forEach { item ->
                if (item == tab) Button(onClick = { onTabSelected(item) }) { Text(item.name) }
                else OutlinedButton(onClick = { onTabSelected(item) }) { Text(item.name) }
            }
        }
        when (tab) {
            EditorTab.CODE -> Row(Modifier.weight(1f)) {
                LazyColumn(Modifier.width(112.dp).padding(end = 4.dp)) {
                    items(tool.fileNames.distinct().sorted()) { file ->
                        TextButton(onClick = { onFileSelected(file) }) {
                            Text(if (file in tool.binaryFiles) "◆ $file" else file, maxLines = 1, fontSize = 10.sp)
                        }
                    }
                    item {
                        TextButton(onClick = onAddFile) { Text("+ File") }
                        TextButton(onClick = onImportFiles) { Text("Import file") }
                    }
                }
                if (selectedFile in tool.binaryFiles) {
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Binary asset", fontWeight = FontWeight.Bold)
                        Text(selectedFile, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        Text("${tool.binaryFiles[selectedFile]?.size ?: 0} bytes · data disimpan tanpa konversi teks.", fontSize = 11.sp)
                        Text("File ini bisa dipakai sebagai asset oleh runtime yang kompatibel. Rabish tidak otomatis memuat library native yang belum dipercaya.", fontSize = 11.sp)
                    }
                } else {
                    BasicTextField(
                        value = tool.files[selectedFile].orEmpty(),
                        onValueChange = {
                            if (it.toByteArray(Charsets.UTF_8).size <= 256 * 1024) {
                                onChanged(tool.copy(files = tool.files + (selectedFile to it)))
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer).padding(10.dp),
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp, lineHeight = 18.sp),
                        visualTransformation = SimpleSyntaxHighlighting(selectedFile.substringAfterLast('.', "")),
                    )
                }
            }
            EditorTab.PREVIEW -> {
                StaticToolPreview(tool, Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp))
                Text("Web runtime aktif: JavaScript dan request internet diizinkan. File lokal tetap terisolasi dari penyimpanan browser.", style = MaterialTheme.typography.labelSmall)
            }
            EditorTab.CONSOLE -> Column(
                Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp)).padding(12.dp),
            ) {
                Text("Rabish Tools Console", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(status, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onRunScript, enabled = !isExecuting) { Text("Jalankan JS") }
                        OutlinedButton(onClick = onRunPython, enabled = !isExecuting) { Text("Jalankan Python") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = onRunSql, enabled = !isExecuting) { Text("Jalankan SQL") }
                        OutlinedButton(onClick = onRunLua, enabled = !isExecuting) { Text("Jalankan Lua") }
                    }
                }
                Text(consoleOutput, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    modifier = Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)).padding(8.dp))
                Text("JS/Lua: download(url, filename, sha256?) · Python: rabish.download(url, filename, sha256=...). Asset otomatis masuk assets/.", fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Runtime aktif: JavaScript, Python 3.11, SQLite SQL, dan Lua 5.2-compatible. Bahasa lain masih memerlukan engine/compiler masing-masing.", fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Hanya jalankan kode yang dipercaya. Runtime berjalan di proses aplikasi; Python timeout best-effort, bukan isolasi OS.", fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                Text("CPU budget", fontWeight = FontWeight.SemiBold)
                Text(
                    "${RabishToolsCpuBudget.workerCount} worker paralel · ${RabishToolsCpuBudget.reservedCores} core disisakan untuk browser/UI",
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                )
                Text(
                    "Eksekusi JavaScript berjalan di worker pool terbatas; satu core logis disisakan bila perangkat memiliki lebih dari satu core.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
}

@Composable
private fun StaticToolPreview(tool: RabishToolsStore.Tool, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val html by produceState(initialValue = "", tool) {
        value = withContext(RabishToolsCpuBudget.dispatcher) { staticPreview(tool) }
    }
    val webView = remember(context) { safePreviewWebView(context) }
    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }
    AndroidView(
        factory = { webView },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL("https://rabish.invalid/", html, "text/html", "UTF-8", null)
            }
        },
        modifier = modifier,
    )
}

private fun safePreviewWebView(context: Context) = WebView(context).apply {
    settings.javaScriptEnabled = true
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.loadsImagesAutomatically = true
    settings.blockNetworkLoads = false
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.allowFileAccessFromFileURLs = false
    settings.allowUniversalAccessFromFileURLs = false
    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.safeBrowsingEnabled = true
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val scheme = request?.url?.scheme?.lowercase(Locale.ROOT)
            // Keep navigation inside the preview and permit ordinary web resources only.
            return scheme != "https" && scheme != "http"
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: android.webkit.SslErrorHandler?,
            error: android.net.http.SslError?,
        ) {
            handler?.cancel()
        }
    }
}

private fun staticPreview(tool: RabishToolsStore.Tool): String {
    val html = tool.files[tool.entry]?.takeIf { tool.entry.endsWith(".html", true) }
        ?: tool.files["index.html"].orEmpty()
    val css = tool.files["style.css"].orEmpty()
    val js = tool.files["main.js"].orEmpty()
    if (html.toByteArray().size > 64 * 1024 || css.toByteArray().size > 16 * 1024 || js.toByteArray().size > 256 * 1024) {
        return "<html><body><p>Preview dibatasi: HTML 64 KB, CSS 16 KB, JavaScript 256 KB.</p></body></html>"
    }
    if (html.isBlank()) return "<html><body><p>Project ini belum memiliki index.html untuk preview web.</p></body></html>"

    val csp = "default-src https: http: data: blob:; " +
        "script-src https: http: 'unsafe-inline'; connect-src https: http: ws: wss:; " +
        "style-src https: http: 'unsafe-inline'; img-src https: http: data: blob:; " +
        "font-src https: http: data:; media-src https: http: blob:; " +
        "frame-src https: http:; object-src 'none'; base-uri 'none'; form-action https: http:"
    val safeCss = css.replace("</style", "<\\/style", ignoreCase = true)
    val headInjection = "<meta http-equiv=\"Content-Security-Policy\" content=\"$csp\"><style>$safeCss</style>"
    var output = if (Regex("<head[^>]*>", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
        html.replace(Regex("</head>", RegexOption.IGNORE_CASE), "$headInjection</head>")
    } else {
        "<head>$headInjection</head>$html"
    }

    // main.js is a project-local source file. Inline only this bounded project file so the
    // preview can execute it without granting WebView access to app files or content URIs.
    val alreadyLoadsMain = Regex("<script[^>]+src\\s*=\\s*['\"][^'\"]*main\\.js(?:[?#][^'\"]*)?['\"]", RegexOption.IGNORE_CASE)
        .containsMatchIn(output)
    if (js.isNotBlank() && !alreadyLoadsMain) {
        val safeJs = js.replace(Regex("</script", RegexOption.IGNORE_CASE), "<\\\\/script")
        val script = "<script>$safeJs</script>"
        output = if (Regex("</body>", RegexOption.IGNORE_CASE).containsMatchIn(output)) {
            output.replace(Regex("</body>", RegexOption.IGNORE_CASE), "$script</body>")
        } else output + script
    }
    return output
}

private class SimpleSyntaxHighlighting(private val extension: String) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        val pattern = when (extension.lowercase(Locale.ROOT).removePrefix(".")) {
            "kt", "kts", "java", "gradle", "aidl" -> "\\b(package|import|class|interface|object|fun|val|var|override|private|protected|public|internal|data|sealed|enum|companion|suspend|inline|return|if|else|when|for|while|try|catch|throw|null|true|false|new|static|final|void|extends|implements)\\b"
            "py", "pyw", "pyi" -> "\\b(def|class|return|import|from|if|else|elif|for|while|try|except|with|as|True|False|None|async|await|yield|lambda|pass)\\b"
            "html", "htm", "xml", "svg" -> "</?[A-Za-z][^>]*>|&[A-Za-z0-9#]+;"
            "css", "scss" -> "[.#]?[A-Za-z_-][A-Za-z0-9_-]*|#[0-9A-Fa-f]{3,8}"
