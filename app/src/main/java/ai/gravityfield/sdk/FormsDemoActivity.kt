package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.*
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import java.net.ServerSocket
import java.net.InetAddress
import kotlin.concurrent.thread

/** Local-only SDK form example. The View and Compose buttons use the same SDK opening path. */
class FormsDemoActivity : ComponentActivity() {
    private lateinit var server: ServerSocket
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        server=ServerSocket(0,50,InetAddress.getByName("127.0.0.1"))
        val data=assets.open("form-demo.json").bufferedReader().use { it.readText() }.replace("LOCAL_SERVER","http://127.0.0.1:${server.localPort}")
        thread(isDaemon=true,name="LocalFormDemo") {
            while(!server.isClosed) {
                val socket=try {server.accept()} catch (_:Exception) {break}
                thread(isDaemon=true) { socket.use {
                    val input=java.io.BufferedInputStream(it.getInputStream())
                    fun line():String { val text=StringBuilder();while(true) {val c=input.read();if(c<0 || c==10) break;if(c!=13) text.append(c.toChar())};return text.toString() }
                    val first=line();var size=0
                    while(true) { val header=line();if(header.isEmpty()) break;if(header.startsWith("Content-Length:",true)) size=header.substringAfter(':').trim().toInt() }
                    val body=ByteArray(size);var read=0;while(read<size) { val n=input.read(body,read,size-read);if(n<0) break;read+=n }
                    val response=if(first.contains("/choose")) "{\"data\":$data}" else "{\"campaigns\":[{\"campaignId\":\"survey-campaign\",\"priority\":1}]}"
                    val bytes=response.toByteArray()
                    it.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()+bytes)
                } }
            }
        }
        GravitySDK.initialize(this,"local-forms","local-forms",{})
        GravitySDK.instance.setOptions(null,null,"http://127.0.0.1:${server.localPort}")
        GravitySDK.instance.setUser("local-form-user","local-session")
        val show={ GravitySDK.instance.trackView(PageContext(ContextType.OTHER,emptyList(),"/forms-demo"),this) }
        if(intent.getBooleanExtra("viewHost",false)) {
            setContentView(LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; addView(Button(context).apply {text="Show SDK form";setOnClickListener{show()} }) })
        } else setContent { MaterialTheme { Column { Text("Local SDK form example");Button(onClick=show) {Text("Show SDK form")} } } }
    }
    override fun onDestroy() { server.close();super.onDestroy() }
}
