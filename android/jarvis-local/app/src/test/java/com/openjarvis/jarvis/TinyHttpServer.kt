package com.openjarvis.jarvis

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Just enough HTTP/1.1 for the connector tests (the JDK server is not on Android's classpath). */
class TinyHttpServer(private val handler: (Request) -> Response) : AutoCloseable {
    class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
        fun header(name: String) = headers[name.lowercase()]
    }

    class Response(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    @Volatile
    private var running = true

    init {
        thread(isDaemon = true) {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    private fun readLine(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("UTF-8")
    }

    private fun serve(client: Socket) {
        client.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val first = readLine(input).split(" ")
            if (first.size < 2) return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            val r = handler(Request(first[0], first[1], headers, body.toString(Charsets.UTF_8)))
            val bytes = r.body.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder("HTTP/1.1 ${r.status} OK\r\n")
            r.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            sb.append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
            val out = s.getOutputStream()
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    override fun close() {
        running = false
        socket.close()
    }
}
