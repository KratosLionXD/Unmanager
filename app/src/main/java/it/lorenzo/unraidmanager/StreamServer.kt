package it.lorenzo.unraidmanager

import android.webkit.MimeTypeMap
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Piccolo server HTTP su 127.0.0.1 che serve i file dell'Unraid (via SFTP) con supporto Range: permette ai player video di fare streaming. */
class StreamServer(private val client: UnraidClient) {
    private var server: ServerSocket? = null
    private val paths = ConcurrentHashMap<String, String>()

    @Synchronized
    private fun ensureStarted(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = ss
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                val sock = try { ss.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { runCatching { handle(sock) } ; runCatching { sock.close() } }
            }
        }
        return ss.localPort
    }

    fun urlFor(path: String): String {
        val port = ensureStarted()
        val token = UUID.randomUUID().toString()
        paths[token] = path
        return "http://127.0.0.1:$port/$token/${android.net.Uri.encode(path.substringAfterLast('/'))}"
    }

    fun stop() { runCatching { server?.close() }; server = null; paths.clear() }

    private fun handle(sock: Socket) {
        val input = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val reqLine = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val l = input.readLine() ?: break
            if (l.isEmpty()) break
            if (l.startsWith("Range:", true)) range = l.substringAfter(":").trim()
        }
        val token = reqLine.split(" ").getOrNull(1)?.trim('/')?.substringBefore('/') ?: return
        val path = paths[token]
        val out = sock.getOutputStream()
        if (path == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
        val total = client.fileSize(path)
        var start = 0L; var end = total - 1
        range?.let { r ->
            Regex("bytes=([0-9]*)-([0-9]*)").find(r)?.let { m ->
                val a = m.groupValues[1]; val b = m.groupValues[2]
                if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1) }
                else if (b.isNotEmpty()) start = maxOf(0, total - b.toLong())
            }
        }
        if (start >= total) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
        val len = end - start + 1
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        val head = StringBuilder(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
        if (range != null) head.append("Content-Range: bytes $start-$end/$total\r\n")
        head.append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray()); out.flush()
        client.readFrom(path, start) { ins ->
            val buf = ByteArray(64 * 1024); var left = len
            while (left > 0) {
                val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n); left -= n
            }
            out.flush()
        }
    }
}
