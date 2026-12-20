package ai.gravityfield.gravity_sdk

import android.graphics.Bitmap
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Ephemeral loopback-only image fixture; no process or forwarded port is required. */
internal class ImageFixtureServer : AutoCloseable {
    private val socket=ServerSocket(0,20,InetAddress.getByName("127.0.0.1"))
    private val clients=CopyOnWriteArrayList<Socket>()
    private val workers=CopyOnWriteArrayList<Thread>()
    val url="http://127.0.0.1:${socket.localPort}"
    private val png=java.io.ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(280,160,Bitmap.Config.ARGB_8888).also { image ->
            image.eraseColor(android.graphics.Color.BLUE)
            image.compress(Bitmap.CompressFormat.PNG,100,out)
            image.recycle()
        }
    }.toByteArray()
    init { thread(isDaemon=true,name="ImageFixtureServer") {
        while(!socket.isClosed) {
            val client=try {socket.accept()}catch(_:java.io.IOException){break}
            clients.add(client)
            workers.add(thread(isDaemon=true) {
                try { client.use { connection ->
                    connection.soTimeout=5000
                    val input=BufferedReader(InputStreamReader(connection.getInputStream()))
                    val path=input.readLine().orEmpty().split(" ").getOrElse(1){"/missing"}
                    while(!input.readLine().isNullOrEmpty()) { }
                    val missing=path.startsWith("/missing")
                    if(!missing)Thread.sleep(if(path.startsWith("/slow20"))20000 else 8000)
                    val bytes=if(missing)ByteArray(0) else png
                    connection.getOutputStream().apply {
                        write(("HTTP/1.1 ${if(missing) "404 Not Found" else "200 OK"}\r\nContent-Type: image/png\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        write(bytes);flush()
                    }
                } } catch(_:java.io.IOException) { } catch(_:InterruptedException) { }
                finally {clients.remove(client)}
            })
        }
    } }
    override fun close() {socket.close();clients.forEach{runCatching{it.close()}};workers.forEach{it.interrupt()}}
}
