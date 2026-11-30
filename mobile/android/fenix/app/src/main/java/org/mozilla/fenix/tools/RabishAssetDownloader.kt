/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */
package org.mozilla.fenix.tools

import java.io.File
import java.io.FileOutputStream
import android.system.Os
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** HTTPS-only, bounded, atomic downloads into a project's private assets directory. */
internal object RabishAssetDownloader {
    fun download(url: String, assetsDirectory: File, requestedName: String? = null, expectedSha256: String? = null): String {
        val directory = assetsDirectory.canonicalFile
        check(directory.exists() || directory.mkdirs()) { "Assets directory could not be created." }
        var currentUrl = url
        var connection: HttpURLConnection? = null
        var redirects = 0
        try {
            while (true) {
                validatePublicHttps(currentUrl)
                connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "RabishTools/1.0")
                }
                val code = connection.responseCode
                if (code in 300..399) {
                    check(redirects++ < MAX_REDIRECTS) { "Too many download redirects." }
                    val location = connection.getHeaderField("Location") ?: error("Redirect without Location header.")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    connection.disconnect()
                    connection = null
                    continue
                }
                check(code in 200..299) { "Download failed with HTTP $code." }
                break
            }

            val safeName = safeFileName(requestedName ?: URL(currentUrl).path.substringAfterLast('/'))
            val target = File(directory, safeName).canonicalFile
            check(target.parentFile == directory) { "Asset path escapes the project assets directory." }
            val length = connection!!.contentLengthLong
            require(length < 0 || length <= MAX_DOWNLOAD_BYTES) { "Download exceeds the 64 MiB limit." }
            val temporary = File.createTempFile(".rabish-download-", ".part", directory)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            try {
                connection.inputStream.use { input ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= MAX_DOWNLOAD_BYTES) { "Download exceeds the 64 MiB limit." }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                if (!expectedSha256.isNullOrBlank()) {
                    val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                    require(actual.equals(expectedSha256, ignoreCase = true)) { "SHA-256 checksum mismatch." }
                }
                Os.rename(temporary.absolutePath, target.absolutePath)
            } finally {
                temporary.delete()
            }
            return target.absolutePath
        } finally {
            connection?.disconnect()
        }
    }

    private fun validatePublicHttps(value: String) {
        val parsed = URL(value)
        require(parsed.protocol.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()) {
            "Only HTTPS download URLs are allowed."
        }
        require(parsed.userInfo == null && (parsed.port == -1 || parsed.port == 443)) {
            "Credentials and non-standard HTTPS ports are not allowed."
        }
        val host = parsed.host.removePrefix("[").removeSuffix("]")
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.all { address ->
            !address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                !address.isSiteLocalAddress && !address.isMulticastAddress
        }) { "Downloads to local or private network addresses are blocked." }
    }

    private fun safeFileName(value: String): String {
        val name = value.substringAfterLast('/').substringAfterLast('\\').trim()
        require(name.isNotBlank() && name != "." && name != ".." && name.length <= 120 &&
            name.matches(Regex("[A-Za-z0-9._-]+"))) { "Invalid asset filename." }
        return name
    }

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024
}
