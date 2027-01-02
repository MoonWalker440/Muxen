// SPDX-License-Identifier: GPL-2.0-or-later
// A very small web server so another device on the same Wi-Fi can hand files and links to the phone.
package com.krish.subextractor.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val LETTERS = "abcdefghjkmnpqrstuvwxyz23456789"

/**
 * Serves one page under a secret path. [file] gets an uploaded file as a stream of [Long] bytes and
 * says what it did; [link] gets a web link. Closes for good after too many wrong addresses.
 */
class LanDrop(
    private val file: (name: String, body: InputStream, length: Long) -> String,
    private val link: (url: String) -> String,
    port: Int = 0,
) : Closeable {
    private val random = SecureRandom()
    val code: String = (1..8).map { LETTERS[random.nextInt(LETTERS.length)] }.joinToString("")
    private val server = ServerSocket(port)
    val port: Int get() = server.localPort
    private val wrong = AtomicInteger()
    private val workers = Executors.newFixedThreadPool(4)

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                runCatching { workers.execute { socket.use { runCatching { serve(it) } } } }.onFailure { socket.close() }
            }
        }
    }

    override fun close() {
        runCatching { server.close() }
        workers.shutdownNow()
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 30_000
        val input = socket.getInputStream().buffered()
        val request = line(input)?.split(' ') ?: return
        if (request.size < 2) return
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val header = line(input) ?: return
            if (header.isEmpty()) break
            if (++count > 100) return
            headers[header.substringBefore(':').trim().lowercase()] = header.substringAfter(':').trim()
        }
        val (method, target) = request
        val path = target.substringBefore('?')
        fun reply(status: String, text: String, type: String = "text/plain") {
            val bytes = text.toByteArray()
            val out = socket.getOutputStream()
            out.write(
                ("HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                    "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            out.write(bytes)
            out.flush()
        }
        if (path != "/$code" && !path.startsWith("/$code/")) {
            reply("404 Not Found", "Not found")
            if (path != "/favicon.ico" && wrong.incrementAndGet() >= 20) close()
            return
        }
        val length = headers["content-length"]?.toLongOrNull() ?: -1L
        try {
            when {
                method == "GET" && path == "/$code" -> reply("200 OK", PAGE.replace("CODE", code), "text/html")
                method == "POST" && path == "/$code/file" -> {
                    if (length < 0) return reply("411 Length Required", "The size is missing.")
                    val query = target.substringAfter('?', "")
                    val name = URLDecoder.decode(query.removePrefix("name="), "UTF-8")
                        .replace('\\', '/').substringAfterLast('/').trim()
                        .filter { it >= ' ' && it !in "\"*:<>?|" }.trimStart('.').takeLast(150).ifEmpty { "file" }
                    val body = Limited(input, length)
                    val done = file(name, body, length)
                    reply("200 OK", done)
                }
                method == "POST" && path == "/$code/link" -> {
                    if (length !in 1..8192) return reply("400 Bad Request", "Send one link.")
                    val url = Limited(input, length).readBytes().decodeToString().trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        return reply("400 Bad Request", "Only http and https links work.")
                    }
                    reply("200 OK", link(url))
                }
                else -> reply("404 Not Found", "Not found")
            }
        } catch (e: IOException) {
            reply("500 Internal Server Error", e.message ?: "Failed")
        }
    }

    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (out.length < 8192) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return out.toString().trimEnd('\r')
            out.append(c.toChar())
        }
        return null
    }

    /** Only the bytes of this request, and an error when they stop early. */
    private class Limited(private val from: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = from.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The upload stopped early.")
            left -= n
            return n
        }
    }

    companion object {
        /** True for addresses of the local network only. */
        fun isLocal(address: InetAddress) = address.isSiteLocalAddress

        private val PAGE = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Muxen drop</title><style>
body{font-family:sans-serif;background:#000;color:#fff;max-width:760px;margin:0 auto;padding:20px}
section{border:1px solid #333;border-radius:16px;padding:16px;margin:12px 0}
textarea,input[type=url]{width:100%;box-sizing:border-box;background:#111;color:#fff;border:1px solid #444;border-radius:8px;padding:8px}
textarea{height:50vh;font-family:monospace}button{margin-top:8px;padding:8px 18px;border-radius:20px;border:1px solid #ffc107;background:#000;color:#ffc107}
</style></head><body><h2>Muxen</h2>
<section><b>Send files to the phone</b><br><input type="file" id="f" multiple><br><button onclick="files()">Send</button></section>
<section><b>Send a link</b><input type="url" id="u" placeholder="https://"><button onclick="link()">Send</button></section>
<section><b>Edit a subtitle here</b><br><input type="file" id="s" accept=".srt,.ass,.ssa,.vtt" onchange="openSub()">
<textarea id="t" spellcheck="false"></textarea><button onclick="saveSub()">Save to phone</button></section>
<p id="o"></p><script>
const o=document.getElementById('o');let sub='subtitle.srt';
async function post(path,body){const r=await fetch('/CODE/'+path,{method:'POST',body});return r.text()}
async function send(name,data){o.textContent='Sending '+name+'...';o.textContent=await post('file?name='+encodeURIComponent(name),data)}
async function files(){for(const f of document.getElementById('f').files){try{await send(f.name,f)}catch(e){o.textContent='Failed: '+f.name}}}
async function link(){o.textContent=await post('link',document.getElementById('u').value)}
async function openSub(){const f=document.getElementById('s').files[0];if(f){sub=f.name;document.getElementById('t').value=await f.text()}}
function saveSub(){send(sub,new Blob([document.getElementById('t').value]))}
</script></body></html>"""
    }
}
