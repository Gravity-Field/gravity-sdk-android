package ai.gravityfield.sdk

import ai.gravityfield.gravity_sdk.GravitySDK
import ai.gravityfield.gravity_sdk.models.OfflineQueueSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manual QA of offline `/event` delivery: how many events wait in the queue of the current key
 * and section, an explicit flush and clear, and the `enabled` setting. Polling reads the local
 * queue only; nothing is sent unless a button is pressed.
 */
@Composable
fun OfflineQueuePanel() {
    // GravitySDK.instance is read when used: a later initialize replaces the instance.
    val scope = rememberCoroutineScope()
    var pending by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(GravitySDK.instance.offlineQueueSettings.enabled) }
    var status by remember { mutableStateOf("") }
    // Results of an older operation must not overwrite the status of a newer one.
    var operation by remember { mutableIntStateOf(0) }

    suspend fun refresh() {
        try { pending = GravitySDK.instance.getPendingDeliveries() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { status = "getPendingDeliveries() failed: ${failure.message}" }
    }

    fun run(label: String, action: suspend () -> Unit) {
        val op = ++operation
        status = "$label…"
        scope.launch {
            val startedAt = System.currentTimeMillis()
            val result = try {
                action()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failure.message ?: failure.javaClass.simpleName
            }
            refresh()
            if (op != operation) return@launch
            val took = System.currentTimeMillis() - startedAt
            status = if (result == null) "$label done in $took ms, pending $pending" else "$label failed: $result"
        }
    }

    // Polls only while the screen is started: a stopped Activity reads nothing.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                refresh()
                delay(1_000)
            }
        }
    }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Offline queue: $pending pending", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Queue enabled", modifier = Modifier.weight(1f))
            Switch(
                checked = enabled,
                onCheckedChange = { value ->
                    val sdk = GravitySDK.instance
                    val current = sdk.offlineQueueSettings
                    // No copy(): fields are passed one by one so the limits stay as they are.
                    sdk.offlineQueueSettings = OfflineQueueSettings(
                        enabled = value,
                        maxEntries = current.maxEntries,
                        maxAgeMillis = current.maxAgeMillis,
                    )
                    enabled = value
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { run("Refresh") { } }) { Text("Refresh") }
            Button(onClick = { run("flushQueue()") { GravitySDK.instance.flushQueue() } }) { Text("Flush") }
            OutlinedButton(onClick = { run("clearQueue()") { GravitySDK.instance.clearQueue() } }) { Text("Clear") }
        }
        if (status.isNotEmpty()) {
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }
}
