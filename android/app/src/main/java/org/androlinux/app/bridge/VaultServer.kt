package org.androlinux.app.bridge

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * The bridge between Linux and the key vault: a Unix socket inside the rootfs
 * (/run/androlinux/vault.sock as Linux sees it). Only processes running as this
 * app's own user (that is, the Linux world) may talk to it.
 */
class VaultServer(private val socketFile: File, private val protocol: VaultProtocol) {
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
        thread(name = "vault-server", isDaemon = true) {
            while (server === srv) {
                val client = try { srv.accept() } catch (e: Exception) { break }
                thread(name = "vault-client", isDaemon = true) { serve(client) }
            }
        }
    }

    private fun serve(client: LocalSocket) {
        client.use {
            if (it.peerCredentials.uid != Process.myUid()) {
                Log.w(TAG, "refused vault connection from uid ${it.peerCredentials.uid}")
                return
            }
            it.soTimeout = 10_000
            val line = it.inputStream.bufferedReader().readLine() ?: return
            it.outputStream.write((protocol.handleLine(line) + "\n").toByteArray())
            it.outputStream.flush()
        }
    }

    fun stop() {
        val srv = server
        server = null
        runCatching { srv?.close() }
        runCatching { bound?.close() }
        socketFile.delete()
    }

    private companion object { const val TAG = "VaultServer" }
}
