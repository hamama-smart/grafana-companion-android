package io.github.yogevm15.grafana.data

import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** Sockets that can't be read on [thread], as Android does with an app's main thread. */
class ForbiddenThreadSockets(private val thread: Thread) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun getInputStream(): InputStream {
            val input = super.getInputStream()
            return object : InputStream() {
                private fun check() = check(Thread.currentThread() !== thread) { "Network on the main thread" }

                override fun read(): Int {
                    check()
                    return input.read()
                }

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    check()
                    return input.read(bytes, offset, length)
                }

                override fun available() = input.available()

                override fun close() = input.close()
            }
        }
    }

    override fun createSocket(host: String, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = throw UnsupportedOperationException()
}
