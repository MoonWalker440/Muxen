// SPDX-License-Identifier: GPL-2.0-or-later
// Turns share links into downloadable files and reads them over HTTP.
package com.krish.subextractor.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** One downloadable file, or one file inside a remote archive. */
data class LinkFile(
    val url: String,
    val name: String,
    /** -1 when the server does not say. */
    val size: Long = -1,
    val headers: Map<String, String> = emptyMap(),
    /** False when the server cannot start in the middle of the file. */
    val ranges: Boolean = true,
    /** Where this file starts inside the file at [url]. Used for archive entries. */
    val start: Long = 0,
    val deflated: Boolean = false,
    val packedSize: Long = -1,
)

/** An error whose message can be shown to the user as it is. */
class LinkException(message: String) : IOException(message)

private const val AGENT = "Mozilla/5.0"
private const val GOFILE_API = "https://api.gofile.io"
// GoFile signs website requests with this key and changes it from time to time.
private const val GOFILE_KEY = "12af056dacea0b"

private val PIXELDRAIN = Regex("""^https?://(?:www\.)?pixeldrain\.(com|net|dev)/(u|l|api/file|api/list)/([A-Za-z0-9_-]+).*""")
private val GOFILE = Regex("""^https?://(?:www\.)?gofile\.io/d/([A-Za-z0-9-]+).*""")
private val DRIVE = Regex("""^https?://drive\.google\.com/(?:file/d/([\w-]+)|(?:open|uc)\?(?:.*&)?id=([\w-]+)).*""")

private fun sha256(text: String) = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

fun gofileWebsiteToken(accountToken: String, nowSeconds: Long): String =
    sha256("$AGENT::en-US::$accountToken::${nowSeconds / 14400}::$GOFILE_KEY")

fun fileNameFrom(disposition: String?, url: String): String {
    var name: String? = null
    if (disposition != null) {
        Regex("""filename\*\s*=\s*[\w-]+''([^;]+)""", RegexOption.IGNORE_CASE).find(disposition)?.let {
            name = decode(it.groupValues[1].trim())
        }
        if (name == null) {
            Regex("""filename\s*=\s*(?:"([^"]*)"|([^;]+))""", RegexOption.IGNORE_CASE).find(disposition)?.let {
                name = it.groupValues[1].ifEmpty { it.groupValues[2].trim() }
            }
        }
    }
    val path = name ?: decode(url.substringBefore('#').substringBefore('?').substringAfter("://").substringAfter('/', ""))
    return path.substringAfterLast('/').substringAfterLast('\\').trim().takeLast(150).ifBlank { "download" }
}

private fun decode(text: String) = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)

/** Opens [url] and follows redirects. Private headers are not sent on to another site. */
private fun open(url: String, headers: Map<String, String>, range: String?, body: ByteArray? = null): HttpURLConnection {
    var current = URL(url)
    val origin = current.host.split('.').takeLast(2)
    repeat(10) {
        if (current.protocol != "http" && current.protocol != "https") throw LinkException("Only http and https links work.")
        val connection = current.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 20_000
        connection.readTimeout = 45_000
        connection.setRequestProperty("User-Agent", AGENT)
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (current.host.split('.').takeLast(2) == origin) {
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        }
        range?.let { connection.setRequestProperty("Range", it) }
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body) }
        }
        val code = connection.responseCode
        if (code in intArrayOf(301, 302, 303, 307, 308)) {
            val next = connection.getHeaderField("Location") ?: throw LinkException("The server redirected nowhere.")
            connection.disconnect()
            current = URL(current, next)
        } else {
            return connection
        }
    }
    throw LinkException("The link redirects too many times.")
}

private fun failure(connection: HttpURLConnection): LinkException {
    val code = connection.responseCode
    val detail = runCatching { connection.errorStream?.bufferedReader()?.use { it.readText().take(400) } }.getOrNull().orEmpty()
    connection.disconnect()
    return LinkException(
        when {
            "captcha_required" in detail -> "Pixeldrain wants a captcha for this file. Open the link in a browser and download it there."
            "rate_limit" in detail || code == 429 -> "The host is limiting downloads right now. Try again later."
            code == 401 || code == 403 -> "The host refused this link ($code). It may be private or expired."
            code == 404 || code == 410 -> "The file was not found. The link may have expired."
            else -> "The server answered with error $code."
        },
    )
}

private fun json(url: String, headers: Map<String, String>, body: ByteArray? = null): Map<*, *> {
    val connection = open(url, headers, null, body)
    if (connection.responseCode !in 200..299) throw failure(connection)
    val text = connection.inputStream.bufferedReader().use { it.readText() }
    return parseJson(text) as? Map<*, *> ?: throw LinkException("The server sent an unreadable reply.")
}

/** Asks the server for the first byte to learn the name, size and whether seeking works. */
fun probe(url: String, headers: Map<String, String> = emptyMap(), knownName: String? = null): LinkFile {
    val connection = open(url, headers, "bytes=0-0")
    try {
        val code = connection.responseCode
        if (code != 200 && code != 206) throw failure(connection)
        val disposition = connection.getHeaderField("Content-Disposition")
        val type = connection.contentType.orEmpty().lowercase()
        if (type.startsWith("text/html") && disposition?.startsWith("attachment") != true) {
            throw LinkException("This link opens a web page, not a file. Copy the direct download link from that page.")
        }
        val size = if (code == 206) {
            connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
        } else {
            connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        }
        val name = knownName ?: fileNameFrom(disposition, connection.url.toString())
        return LinkFile(url, name, size, headers, ranges = code == 206)
    } finally {
        connection.disconnect()
    }
}

/** Lists the files behind a link. Sizes and names may still need [probe]. */
fun resolveLink(input: String): List<LinkFile> {
    var text = input.trim()
    if (!text.contains("://")) text = "https://$text"

    PIXELDRAIN.matchEntire(text)?.let { match ->
        val (domain, type, id) = match.destructured
        val base = "https://pixeldrain.$domain/api"
        if (type == "l" || type == "api/list") {
            val files = json("$base/list/$id", emptyMap())["files"] as? List<*> ?: emptyList<Any>()
            return files.filterIsInstance<Map<*, *>>().map {
                LinkFile("$base/file/${it["id"]}", it["name"].toString(), (it["size"] as? Long) ?: -1L)
            }.ifEmpty { throw LinkException("This Pixeldrain list is empty.") }
        }
        return listOf(probe("$base/file/$id"))
    }

    GOFILE.matchEntire(text)?.let { return gofile(it.groupValues[1]) }

    DRIVE.matchEntire(text)?.let { match ->
        val id = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return listOf(probe("https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"))
    }

    if (text.contains("dropbox.com/")) text = text.replace("dl=0", "dl=1")
    return listOf(probe(text.replace(" ", "%20")))
}

private fun gofile(folder: String): List<LinkFile> {
    fun now() = System.currentTimeMillis() / 1000
    val account = json(
        "$GOFILE_API/accounts",
        mapOf("X-Website-Token" to gofileWebsiteToken("", now()), "X-BL" to "en-US"),
        "{}".toByteArray(),
    )
    val token = (account["data"] as? Map<*, *>)?.get("token") as? String
        ?: throw LinkException("GoFile did not give a guest session. Try again later.")
    val files = ArrayList<LinkFile>()
    val cookie = mapOf("Cookie" to "accountToken=$token")

    fun walk(id: String, depth: Int) {
        val reply = json(
            "$GOFILE_API/contents/${URLEncoder.encode(id, "UTF-8")}?cache=true&sortField=createTime&sortDirection=1",
            mapOf(
                "Authorization" to "Bearer $token",
                "X-Website-Token" to gofileWebsiteToken(token, now()),
                "X-BL" to "en-US",
                "Origin" to "https://gofile.io",
                "Referer" to "https://gofile.io/",
            ),
        )
        if (reply["status"] != "ok") {
            throw LinkException("GoFile refused the request (${reply["status"]}). Open the link in a browser and paste the direct download link.")
        }
        val data = reply["data"] as? Map<*, *> ?: throw LinkException("GoFile sent an unreadable reply.")
        val children = if (data["type"] == "folder") (data["children"] as? Map<*, *>)?.values?.toList().orEmpty() else listOf(data)
        for (child in children.filterIsInstance<Map<*, *>>()) {
            val link = child["link"] as? String
            if (child["type"] == "folder") {
                if (depth < 3) walk(child["id"].toString(), depth + 1)
            } else if (!link.isNullOrBlank()) {
                files.add(LinkFile(link, fileNameFrom(null, "x://x/" + URLEncoder.encode(child["name"].toString(), "UTF-8").replace("+", "%20")), (child["size"] as? Long) ?: -1L, cookie))
            }
        }
    }

    walk(folder, 0)
    return files.ifEmpty { throw LinkException("No downloadable files here. The folder may be empty or password protected.") }
}

private fun InputStream.readUpTo(length: Int): ByteArray {
    val out = ByteArray(length)
    var done = 0
    while (done < length) {
        val n = read(out, done, length - done)
        if (n < 0) break
        done += n
    }
    return if (done == length) out else out.copyOf(done)
}

/** Reads parts of [file]. A packed ZIP entry can only be read from its start. */
fun LinkFile.reader(): RangeReader = RangeReader { offset, length ->
    if (length <= 0) return@RangeReader ByteArray(0)
    stream(offset, length.toLong()).use { it.readUpTo(length) }
}

/** The file's bytes from [offset], unpacked when needed. [length] limits the request. */
private fun LinkFile.stream(offset: Long, length: Long? = null): InputStream {
    if (deflated) {
        if (offset != 0L) throw LinkException("A compressed file inside a ZIP can only be read from its start.")
        val raw = copy(deflated = false, size = packedSize).stream(0, packedSize)
        val inflater = Inflater(true)
        return object : InflaterInputStream(raw, inflater, 64 * 1024) {
            override fun close() {
                super.close()
                inflater.end()
            }
        }
    }
    val from = start + offset
    // An entry inside an archive must never run into the next one.
    val end = when {
        length != null -> from + length - 1
        start > 0 && size >= 0 -> start + size - 1
        else -> null
    }
    val range = if (from == 0L && end == null) null else "bytes=$from-${end ?: ""}"
    val connection = open(url, headers, range)
    val code = connection.responseCode
    if (code != 200 && code != 206) throw failure(connection)
    if (code == 200 && from > 0) {
        connection.disconnect()
        throw LinkException("This server cannot start in the middle of a file.")
    }
    val expected = connection.contentLengthLong
    return object : java.io.FilterInputStream(connection.inputStream) {
        private var seen = 0L

        override fun read(): Int = super.read().also { if (it >= 0) seen++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) seen += it }

        override fun close() {
            // A finished reply leaves the connection open for the next request. Otherwise it is
            // dropped, which avoids reading the rest of a large file.
            if (expected >= 0 && seen >= expected) super.close() else connection.disconnect()
        }
    }
}

/**
 * Downloads [file] into [target]. A partly downloaded [target] is continued when the server
 * allows it. [onBytes] gets the bytes saved so far. Returns false when [cancelled] turns true.
 */
fun download(file: LinkFile, target: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit): Boolean {
    val resumable = file.ranges && !file.deflated
    var attempts = 0
    while (true) {
        var done = if (resumable && target.isFile) target.length() else 0L
        if (file.size >= 0 && done > file.size) done = 0
        if (file.size >= 0 && done == file.size && target.isFile) return true
        val before = done
        try {
            file.stream(done).use { input ->
                FileOutputStream(target, done > 0).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled()) return false
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        onBytes(done)
                    }
                }
            }
            if (file.size < 0 || done == file.size) return true
            throw IOException("The download ended early.")
        } catch (e: LinkException) {
            throw e
        } catch (e: IOException) {
            // Progress resets the count, so a long download survives several short drops.
            if (done - before > 1024 * 1024 && resumable) attempts = 0
            if (++attempts > 4) throw LinkException("Download failed: ${e.message ?: "connection lost"}")
            Thread.sleep(1500L * attempts)
        }
    }
}

/**
 * Reads [file] once and keeps only the bytes in [wanted] (sorted, not overlapping), written at
 * their own places in [target]. Returns false when [cancelled] turns true.
 */
fun fetchRanges(file: LinkFile, wanted: List<LongRange>, target: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit): Boolean {
    var total = 0L
    java.io.RandomAccessFile(target, "rw").use { out ->
        val buffer = ByteArray(256 * 1024)
        // Short gaps are read and thrown away; long ones start a new request.
        for (segment in mergeRanges(wanted, 4L * 1024 * 1024)) {
            var at = segment.first
            var index = wanted.indexOfFirst { it.last >= at }
            var attempts = 0
            while (at <= segment.last) {
                if (cancelled()) return false
                try {
                    file.stream(at, segment.last - at + 1).use { input ->
                        while (at <= segment.last) {
                            if (cancelled()) return false
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), segment.last - at + 1).toInt())
                            if (n < 0) throw IOException("The download ended early.")
                            while (index < wanted.size && wanted[index].last < at) index++
                            var i = index
                            while (i < wanted.size && wanted[i].first < at + n) {
                                val from = maxOf(at, wanted[i].first)
                                val to = minOf(at + n - 1, wanted[i].last)
                                out.seek(from)
                                out.write(buffer, (from - at).toInt(), (to - from + 1).toInt())
                                i++
                            }
                            at += n
                            total += n
                            attempts = 0
                            onBytes(total)
                        }
                    }
                } catch (e: LinkException) {
                    throw e
                } catch (e: IOException) {
                    if (++attempts > 4) throw LinkException("Download failed: ${e.message ?: "connection lost"}")
                    Thread.sleep(1500L * attempts)
                }
            }
        }
    }
    return true
}

/** Sends the whole file into [sink]. Errors of the sink are passed on unchanged. */
fun pipeFile(file: LinkFile, sink: java.io.OutputStream, cancelled: () -> Boolean, onBytes: (Long) -> Unit) {
    var done = 0L
    var attempts = 0
    val buffer = ByteArray(256 * 1024)
    while (true) {
        var input: InputStream? = null
        try {
            while (true) {
                val n = try {
                    val source = input ?: file.stream(done).also { input = it }
                    source.read(buffer)
                } catch (e: LinkException) {
                    throw e
                } catch (e: IOException) {
                    if (++attempts > 4 || !file.ranges || file.deflated) throw LinkException("Download failed: ${e.message ?: "connection lost"}")
                    Thread.sleep(1500L * attempts)
                    break
                }
                if (cancelled()) return
                if (n < 0) {
                    if (file.size >= 0 && done < file.size) throw LinkException("The download ended early.")
                    return
                }
                sink.write(buffer, 0, n)
                done += n
                attempts = 0
                onBytes(done)
            }
        } finally {
            input?.close()
        }
    }
}
