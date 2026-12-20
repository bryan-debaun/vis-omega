package dev.bryandebaun.visomega

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DAYS = 30L

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val available = HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE
        val reader = if (available) HealthReader(HealthConnectClient.getOrCreate(this)) else null
        val exportDir = getExternalFilesDir(null) ?: filesDir
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { ProbeScreen(reader, exportDir) }
            }
        }
    }
}

@Composable
private fun ProbeScreen(reader: HealthReader?, exportDir: File) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Reads the last $DAYS days. Nothing leaves this phone.") }
    var busy by remember { mutableStateOf(false) }

    fun read(reader: HealthReader) {
        busy = true
        status = "Reading…"
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) { export(reader, exportDir) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Failed: ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    val askPermission = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted ->
        if (granted.isEmpty()) status = "No permissions granted, so there is nothing to read." else reader?.let(::read)
    }

    Column(
        Modifier.safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Vis Omega", style = MaterialTheme.typography.headlineLarge)
        if (reader == null) {
            Text("Health Connect is not available on this phone.")
        } else {
            Button(
                enabled = !busy,
                onClick = {
                    scope.launch {
                        if (reader.granted().containsAll(HealthReader.PERMISSIONS)) read(reader)
                        else askPermission.launch(HealthReader.PERMISSIONS)
                    }
                },
            ) { Text("Read my data") }
            Text(status)
        }
    }
}

/** Writes the three files and returns the coverage report to show on screen. */
private suspend fun export(reader: HealthReader, dir: File): String {
    val granted = reader.granted()
    val report = reader.coverage(DAYS, granted).joinToString("\n") { c ->
        val from = if (c.sources.isEmpty()) "" else "  (${c.sources.joinToString()})"
        "${c.type}: ${c.count}$from"
    }
    val skipped = HealthReader.PERMISSIONS.count { it !in granted }
    val text = "Records in the last $DAYS days\n\n$report" +
        if (skipped > 0) "\n\n$skipped data types were not allowed, so they are missing here." else ""
    File(dir, "coverage.txt").writeText(text + "\n")
    File(dir, "workouts.csv").writeText(reader.workoutsCsv(DAYS, granted))
    File(dir, "daily.csv").writeText(reader.dailyCsv(DAYS, granted))
    return "$text\n\nSaved coverage.txt, workouts.csv and daily.csv."
}
