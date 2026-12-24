package app.y8control

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun FirmwareSection() {
    val ctx = LocalContext.current
    val s by Headset.state.collectAsState()
    val o by Ota.state.collectAsState()
    var auth by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Ota.importFile(ctx, uri)
    }
    val connected = s.conn == Conn.CONNECTED

    Section("⬆️ Aggiornamento firmware") {
        Text("Installato: ${s.firmware ?: "–"}  ·  disponibile: ${Ota.OFFICIAL_VERSION} (ufficiale 1Mii, 27/08/2025)")
        Text("Usa la libreria ufficiale JieLi e la connessione di questa app. Il chip ha l'aggiornamento a doppio " +
            "banco: se il trasferimento si interrompe, di solito le cuffie ripartono col firmware vecchio. Il rischio non è zero.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("1 · File", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { Ota.downloadOfficial(ctx) }, enabled = !o.downloading && !o.running) {
                Text(if (o.downloading) "Scarico…" else "Scarica ${Ota.OFFICIAL_VERSION}")
            }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !o.running) { Text("Scegli .ufw") }
        }
        Text(o.fileInfo, fontSize = 13.sp)

        Text("2 · Opzioni", fontWeight = FontWeight.SemiBold)
        SwitchRow("Autenticazione dispositivo", auth,
            "Lasciala attiva (l'app ufficiale la usa). Disattivala solo se l'aggiornamento fallisce con errore di autenticazione.") {
            auth = it
        }

        Text("3 · Aggiorna", fontWeight = FontWeight.SemiBold)
        val battery = s.battery
        if (battery != null && battery < 40)
            Text("⚠ Batteria cuffie al $battery%: caricale almeno al 40% prima di aggiornare.", color = Color(0xFFFFB74D), fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { confirm = true },
                enabled = connected && o.file != null && !o.running && (battery == null || battery >= 40)) {
                Text("Avvia aggiornamento")
            }
            if (o.running) OutlinedButton(onClick = { Ota.cancel() }) { Text("Annulla") }
        }
        if (o.running || o.progress > 0f) {
            Text("${o.phase} ${o.progress.roundToInt()}%")
            LinearProgressIndicator(progress = { (o.progress / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            if (o.running) Text("Non chiudere l'app, non spegnere le cuffie, tieni il telefono vicino.",
                fontSize = 12.sp, color = Color(0xFFFFB74D))
        }
        o.result?.let { Text(it, fontWeight = FontWeight.SemiBold) }
        val crash by CrashLog.last.collectAsState()
        crash?.let { c ->
            Text("⚠ L'app si è chiusa per un errore. Mandami uno screenshot di questo testo:", color = Color(0xFFFFB74D), fontSize = 13.sp)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(c.take(2500), fontSize = 10.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            OutlinedButton(onClick = { CrashLog.clear(ctx) }) { Text("Ho mandato lo screenshot, cancella") }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Aggiornare il firmware?") },
            text = {
                Text("Verrà installato: ${o.fileInfo}\n\n" +
                    "• Cuffie cariche e vicine al telefono\n" +
                    "• YeeMall chiusa\n" +
                    "• Non interrompere fino alla fine (alcuni minuti)\n\n" +
                    "Procedi solo se accetti il rischio residuo.")
            },
            confirmButton = { TextButton(onClick = { confirm = false; Ota.start(ctx, auth) }) { Text("Aggiorna") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Annulla") } },
        )
    }
}
