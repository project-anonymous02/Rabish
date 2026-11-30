/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** SQLite runtime backed by Android's platform SQLite engine. Each run gets a fresh in-memory DB. */
internal object RabishSqlRuntime {
    data class Result(val stdout: String, val stderr: String, val elapsedMillis: Long, val statements: Int) {
        val succeeded: Boolean get() = stderr.isBlank()
        fun formatted(): String = buildString {
            appendLine("[SQLite · ${elapsedMillis} ms · $statements statements]")
            if (stdout.isNotBlank()) appendLine(stdout.trimEnd())
            if (stderr.isNotBlank()) appendLine("SQL error:").appendLine(stderr.trimEnd())
            if (stdout.isBlank() && stderr.isBlank()) appendLine("SQL completed (no result rows).")
        }.take(MAX_OUTPUT_CHARS)
    }

    fun execute(source: String): Result {
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) { "SQL source melebihi batas 256 KB." }
        val started = System.nanoTime()
        val output = StringBuilder()
        var error = ""
        var completed = 0
        val database = SQLiteDatabase.create(null)
        try {
            database.setMaximumSize(MAX_DATABASE_BYTES)
            for (statement in splitStatements(source)) {
                val normalized = stripLeadingComments(statement)
                if (normalized.isBlank()) continue
                try {
                    require(completed < MAX_STATEMENTS) { "SQL script exceeds the $MAX_STATEMENTS statement limit." }
                    require(!isBlockedStatement(normalized)) {
                        "ATTACH/DETACH, PRAGMA changes, and VACUUM INTO are disabled in the in-memory SQL runtime."
                    }
                    val statementType = DatabaseUtils.getSqlStatementType(normalized)
                    val trimmed = normalized.trimStart()
                    val isQuery = statementType == DatabaseUtils.STATEMENT_SELECT ||
                        trimmed.startsWith("WITH", ignoreCase = true) ||
                        trimmed.startsWith("VALUES", ignoreCase = true) ||
                        trimmed.startsWith("EXPLAIN", ignoreCase = true) ||
                        Regex("\\bRETURNING\\b", RegexOption.IGNORE_CASE).containsMatchIn(normalized)
                    if (isQuery) {
                            val cancellation = CancellationSignal()
                            val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
                                Thread(runnable, "Rabish-SQL-timeout").apply { isDaemon = true }
                            }
                            val timeout = scheduler.schedule({ cancellation.cancel() }, QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            try {
                                database.rawQuery(statement, null, cancellation).use { cursor ->
                                val columns = cursor.columnNames
                                if (columns.isNotEmpty()) appendBounded(output, columns.joinToString(" | ") + "\n")
                                var rows = 0
                                while (cursor.moveToNext() && rows < MAX_ROWS) {
                                    appendBounded(output, columns.indices.joinToString(" | ") { index -> cursor.getString(index) ?: "NULL" } + "\n")
                                    rows++
                                }
                                    appendBounded(output, "($rows rows${if (cursor.count > MAX_ROWS) ", truncated" else ""})\n")
                                }
                            } finally {
                                timeout.cancel(false)
                                scheduler.shutdownNow()
                            }
                    } else {
                        database.execSQL(statement)
                    }
                    completed++
                } catch (failure: Exception) {
                    error = "Statement ${completed + 1}: ${(failure.message ?: failure.javaClass.simpleName).take(MAX_ERROR_CHARS)}\n${statement.take(512)}"
                    break
                }
                if (output.length >= MAX_OUTPUT_CHARS) break
            }
        } finally {
            database.close()
        }
        return Result(output.toString(), error, (System.nanoTime() - started) / 1_000_000, completed)
    }

    private fun stripLeadingComments(statement: String): String {
        val leadingComments = Regex("^(?:\\s|--[^\\n]*(?:\\n|$)|/\\*.*?\\*/)*", RegexOption.DOT_MATCHES_ALL)
        return leadingComments.replaceFirst(statement, "").trimStart()
    }

    private fun isBlockedStatement(normalized: String): Boolean =
        Regex("^(ATTACH|DETACH|PRAGMA|VACUUM\\s+INTO)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(normalized)

    private fun splitStatements(source: String): List<String> {
        val statements = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var lineComment = false
        var blockComment = false
        var index = 0
        while (index < source.length) {
            val char = source[index]
            val next = source.getOrNull(index + 1)
            if (lineComment) {
                current.append(char)
                if (char == '\n') lineComment = false
            } else if (blockComment) {
                current.append(char)
                if (char == '*' && next == '/') {
                    current.append(next)
                    index++
                    blockComment = false
                }
            } else if (quote != null) {
                current.append(char)
                if (char == quote) {
                    if (next == quote) {
                        current.append(next)
                        index++
                    } else quote = null
                }
            } else when {
                char == '-' && next == '-' -> { current.append(char).append(next); index++; lineComment = true }
                char == '/' && next == '*' -> { current.append(char).append(next); index++; blockComment = true }
                char == '\'' || char == '"' || char == '`' || char == '[' -> {
                    quote = if (char == '[') ']' else char
                    current.append(char)
                }
                char == ';' -> { if (current.isNotBlank()) statements += current.toString().trim(); current.setLength(0) }
                else -> current.append(char)
            }
            index++
        }
        if (current.isNotBlank()) statements += current.toString().trim()
        return statements
    }

    private fun appendBounded(output: StringBuilder, value: String) {
        if (output.length < MAX_OUTPUT_CHARS) output.append(value.take(MAX_OUTPUT_CHARS - output.length))
    }

    private const val MAX_SOURCE_BYTES = 256 * 1024
    private const val MAX_OUTPUT_CHARS = 32 * 1024
    private const val MAX_ERROR_CHARS = 2 * 1024
    private const val MAX_ROWS = 200
    private const val MAX_STATEMENTS = 500
    private const val MAX_DATABASE_BYTES = 64L * 1024 * 1024
    private const val QUERY_TIMEOUT_SECONDS = 3L
}
