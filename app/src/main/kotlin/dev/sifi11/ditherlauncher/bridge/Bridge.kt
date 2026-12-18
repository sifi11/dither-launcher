package dev.sifi11.ditherlauncher.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.concurrent.thread
import org.json.JSONObject

class BridgeReply(val code: Int, val text: String)

/**
 * The launcher's end of the `dither` command. It listens on a unix socket in the app's private
 * storage, which Ubuntu sees as /run/dither/bridge.sock; nothing outside this app can reach it.
 * Requests are tiny HTTP/1.1 POSTs, so curl is the whole client.
 */
class Bridge(private val socketFile: File, private val handle: (args: List<String>, cwd: String) -> BridgeReply) {
    private var server: LocalServerSocket? = null
    private var listener: LocalSocket? = null

    fun start() {
        if (server != null) return
        socketFile.parentFile?.mkdirs()
        socketFile.delete()
        val socket = LocalSocket(LocalSocket.SOCKET_STREAM)
        socket.bind(LocalSocketAddress(socketFile.path, LocalSocketAddress.Namespace.FILESYSTEM))
        listener = socket
        val server = LocalServerSocket(socket.fileDescriptor).also { this.server = it }
        // The accept loop holds the bound socket itself. If only a field held it, R8 could drop the
        // field, the socket would be collected, and its finalizer would close the fd under the server.
        thread(name = "dither-bridge", isDaemon = true) {
            try {
                while (true) {
                    val client = try {
                        server.accept()
                    } catch (e: Exception) {
                        if (this.server === server) Log.e("DitherBridge", "Bridge stopped accepting", e)
                        break
                    }
                    thread(name = "dither-bridge-client", isDaemon = true) { serve(client) }
                }
            } finally {
                runCatching { socket.close() }
            }
        }
    }

    private fun serve(client: LocalSocket) = client.use {
        val reply = try {
            val body = readRequest(client.inputStream)
            val json = JSONObject(body)
            val args = json.optJSONArray("args")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            handle(args, json.optString("cwd", "/home/dither"))
        } catch (e: Exception) {
            Log.w("DitherBridge", "Bad request", e)
            BridgeReply(400, e.message ?: "Bad request")
        }
        val bytes = reply.text.toByteArray()
        val head = "HTTP/1.1 ${reply.code} ${if (reply.code == 200) "OK" else "Error"}\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        client.outputStream.write(head.toByteArray() + bytes)
        client.outputStream.flush()
    }

    private fun readRequest(input: InputStream): String {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("Connection closed")
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.size() > 16 * 1024) throw IllegalStateException("Headers too long")
        }
        val length = head.toString().lineSequence()
            .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        if (length > 4 shl 20) throw IllegalStateException("Request too large")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) throw IllegalStateException("Connection closed")
            read += n
        }
        return String(body)
    }

    fun stop() {
        runCatching { server?.close() }
        runCatching { listener?.close() }
        server = null
        socketFile.delete()
    }
}
