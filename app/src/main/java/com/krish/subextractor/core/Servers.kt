// SPDX-License-Identifier: GPL-2.0-or-later
// Small FTP and WebDAV clients: list, download and upload.
package com.krish.subextractor.core

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

class Remote(val name: String, val folder: Boolean, val size: Long)

private fun pump(from: InputStream, to: OutputStream, moved: (Long) -> Unit) {
    val buffer = ByteArray(1 shl 16)
    var total = 0L
    while (true) {
        val n = from.read(buffer)
        if (n < 0) break
        to.write(buffer, 0, n)
        total += n
        moved(total)
    }
}

/** Passive-mode FTP. The password is sent unencrypted, so use it on your own network. */
class Ftp(private val host: String, port: Int, user: String, password: String) : AutoCloseable {
    private val control = Socket().apply { connect(InetSocketAddress(host, port), 20_000); soTimeout = 60_000 }
    private val input = BufferedInputStream(control.getInputStream())

    init {
        expect(2)
        if (send("USER ${user.ifEmpty { "anonymous" }}").startsWith("3")) command("PASS $password", 2)
        command("TYPE I", 2)
        send("OPTS UTF8 ON")
    }

    private fun line(): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("The server closed the connection.")
            if (b == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
            bytes.write(b)
        }
    }

    private fun reply(): String {
        val first = line()
        if (first.length > 3 && first[3] == '-') {
            val code = first.take(3)
            var next = line()
            while (!next.startsWith("$code ")) next = line()
            return next
        }
        return first
    }

    private fun expect(kind: Int): String = reply().also { if (!it.startsWith("$kind")) throw IOException("FTP: $it") }

    private fun send(text: String): String {
        require(text.none { it == '\r' || it == '\n' }) { "A name cannot contain a line break." }
        control.getOutputStream().write("$text\r\n".toByteArray())
        return reply()
    }

    private fun command(text: String, kind: Int) = send(text).also { if (!it.startsWith("$kind")) throw IOException("FTP: $it") }

    private fun data(command: String, use: (Socket) -> Unit) {
        val answer = command("PASV", 2)
        val n = Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""").find(answer)?.groupValues ?: throw IOException("FTP: $answer")
        // The server's own address is ignored; many report a private one.
        val socket = Socket()
        socket.connect(InetSocketAddress(host, n[5].toInt() * 256 + n[6].toInt()), 20_000)
        socket.soTimeout = 60_000
        socket.use {
            command(command, 1)
            use(it)
        }
        expect(2)
    }

    fun list(path: String): List<Remote> {
        val out = ArrayList<Remote>()
        data("MLSD $path".trim()) { socket ->
            socket.getInputStream().bufferedReader().forEachLine { entry ->
                val name = entry.substringAfter(' ', "")
                val facts = entry.substringBefore(' ').lowercase()
                if (name.isNotEmpty() && "type=cdir" !in facts && "type=pdir" !in facts) {
                    out.add(Remote(name, "type=dir" in facts, Regex("size=(\\d+)").find(facts)?.groupValues?.get(1)?.toLong() ?: 0))
                }
            }
        }
        return out
    }

    fun download(path: String, to: OutputStream, moved: (Long) -> Unit) = data("RETR $path") { pump(it.getInputStream(), to, moved) }

    fun upload(path: String, from: InputStream, moved: (Long) -> Unit) = data("STOR $path") {
        pump(from, it.getOutputStream(), moved)
        it.shutdownOutput()
    }

    override fun close() {
        runCatching { send("QUIT") }
        runCatching { control.close() }
    }
}

private val RESPONSE = Regex("""<(?:\w+:)?response\b[^>]*>(.*?)</(?:\w+:)?response>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

private fun decodePath(path: String) = URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")

/** The entries of a PROPFIND reply, without the folder that was asked about. */
fun parseDav(body: String, asked: String): List<Remote> = RESPONSE.findAll(body).mapNotNull { match ->
    val part = match.groupValues[1]
    fun tag(name: String) = Regex("""<(?:\w+:)?$name\b[^>]*>([^<]*)<""", RegexOption.IGNORE_CASE).find(part)?.groupValues?.get(1)
    val href = decodePath(tag("href")?.replace("&amp;", "&") ?: return@mapNotNull null).trimEnd('/')
    if (href.substringAfter("://").endsWith(decodePath(asked).trimEnd('/')) && asked.trim('/').isNotEmpty()) return@mapNotNull null
    val name = href.substringAfterLast('/')
    if (name.isEmpty()) return@mapNotNull null
    Remote(name, Regex("""<(?:\w+:)?collection\b""", RegexOption.IGNORE_CASE).containsMatchIn(part), tag("getcontentlength")?.toLongOrNull() ?: 0)
}.toList()

class Dav(base: String, private val user: String, private val password: String) {
    private val root = URI(if ("://" in base) base.trimEnd('/') else "https://${base.trimEnd('/')}")

    private fun address(path: String): URI = URI(root.scheme, root.userInfo, root.host, root.port, (root.path.orEmpty() + "/" + path.trimStart('/')), null, null)

    private fun login() = if (user.isEmpty()) "" else
        "Authorization: Basic ${Base64.getEncoder().encodeToString("$user:$password".toByteArray())}\r\n"

    /** A plain HTTP exchange; Android's own client refuses the PROPFIND method. */
    private fun <T> exchange(method: String, path: String, headers: String, length: Long, body: (OutputStream) -> Unit, read: (InputStream, Long) -> T): T {
        val uri = address(path)
        val secure = uri.scheme.equals("https", true)
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val socket = if (secure) SSLSocketFactory.getDefault().createSocket(uri.host, port) else Socket(uri.host, port)
        socket.use {
            it.soTimeout = 60_000
            if (secure) {
                val session = (it as javax.net.ssl.SSLSocket).session
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(uri.host, session)) throw IOException("The server's certificate does not match its name.")
            }
            val out = it.getOutputStream()
            val target = uri.rawPath.ifEmpty { "/" }
            val host = if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
            out.write("$method $target HTTP/1.0\r\nHost: $host\r\n${login()}${headers}Content-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
            body(out)
            out.flush()
            val input = BufferedInputStream(it.getInputStream())
            fun line(): String {
                val bytes = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0 || b == '\n'.code) return bytes.toString().trimEnd('\r')
                    bytes.append(b.toChar())
                }
            }
            val status = line()
            val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Not a web server.")
            var size = -1L
            while (true) {
                val header = line()
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", true)) size = header.substringAfter(':').trim().toLong()
            }
            if (code !in 200..299) throw IOException("The server answered $code.")
            return read(input, size)
        }
    }

    fun list(path: String): List<Remote> = exchange("PROPFIND", path.trimEnd('/') + "/", "Depth: 1\r\n", 0, {}) { input, _ ->
        parseDav(input.readBytes().decodeToString(), address(path).rawPath)
    }

    fun download(path: String, to: OutputStream, moved: (Long) -> Unit) = exchange("GET", path, "", 0, {}) { input, size ->
        var got = 0L
        pump(input, to) { got = it; moved(it) }
        if (size >= 0 && got < size) throw IOException("The download stopped early.")
    }

    fun upload(path: String, from: InputStream, length: Long, moved: (Long) -> Unit) =
        exchange("PUT", path, "", length, { pump(from, it, moved) }) { _, _ -> }
}
