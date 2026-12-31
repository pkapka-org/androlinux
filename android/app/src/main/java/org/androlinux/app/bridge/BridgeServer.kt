package org.androlinux.app.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * A bridge between Linux and the app: a Unix socket inside the rootfs (for example
 * /run/androlinux/vault.sock as Linux sees it), one JSON request and one reply per
 * connection. Only processes running as this app's own user (that is, the Linux world)
 * may talk to it. Used for the key vault and for phone access.
 */
class BridgeServer(
    private val socketFile: File,
    private val name: String,
    private val handle: (String) -> String,
    /** Optional: may take a connection over for streaming (serial ports); returns true if it did. */
    private val takeOver: ((String, LocalSocket) -> Boolean)? = null,
) {
    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var bound: LocalSocket? = null

    fun start() {
        require(socketFile.absolutePath.length < 100) { "socket path too long: $socketFile" }
        socketFile.parentFile?.mkdirs()
        socketFile.delete()
        val sock = LocalSocket(LocalSocket.SOCKET_STREAM)
        sock.bind(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        bound = sock
        // listen() is called by this constructor.
        val srv = LocalServerSocket(sock.fileDescriptor)
        server = srv
        socketFile.setReadable(false, false); socketFile.setReadable(true, true)
        socketFile.setWritable(false, false); socketFile.setWritable(true, true)
        thread(name = "$name-server", isDaemon = true) {
            while (server === srv) {
                val client = try { srv.accept() } catch (e: Exception) { break }
                thread(name = "$name-client", isDaemon = true) { serve(client) }
            }
        }
    }

    private fun serve(client: LocalSocket) {
        client.use {
            if (it.peerCredentials.uid != Process.myUid()) {
                Log.w(TAG, "refused $name connection from uid ${it.peerCredentials.uid}")
                return
            }
            it.soTimeout = 10_000
            val line = readLine(it.inputStream) ?: return
            if (takeOver?.invoke(line, it) == true) return
            it.outputStream.write((handle(line) + "\n").toByteArray())
            it.outputStream.flush()
        }
    }

    /** One line, read byte by byte so nothing after it is consumed (a streaming connection continues there). */
    private fun readLine(input: java.io.InputStream): String? {
        val buf = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) return buf.toString("UTF-8")
            if (buf.size() > 4 * 1024 * 1024) return null
            buf.write(b)
        }
    }

    fun stop() {
        val srv = server
        server = null
        runCatching { srv?.close() }
        runCatching { bound?.close() }
        socketFile.delete()
    }

    private companion object { const val TAG = "BridgeServer" }
}
