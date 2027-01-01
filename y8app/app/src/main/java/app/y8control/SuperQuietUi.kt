package app.y8control

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuperQuietSection() {
    val ctx = LocalContext.current
    val on by SuperQuiet.running.collectAsState()
    val amb by SuperQuiet.ambientDb.collectAsState()
    val applied by SuperQuiet.appliedDb.collectAsState()
    var intensity by remember { mutableFloatStateOf(SuperQuiet.intensity) }
    var target by remember { mutableStateOf(SuperQuiet.target) }
    var adaptive by remember { mutableStateOf(SuperQuiet.adaptive) }

    val hasMic = { ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { adaptive = true; SuperQuiet.setAdaptive(ctx, true) }
    }

    Section("🔇 Super silenzio") {
        Text("Anti-rumore delle cuffie + un suono di mascheramento che copre ciò che l'ANC lascia passare. " +
            "L'ANC hardware delle Y8+ non ha livelli regolabili: l'intensità qui regola il mascheramento.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SwitchRow("Attivo", on, if (on) "Anti-rumore acceso · mascheramento ${applied?.roundToInt() ?: "–"} dB" else null) {
            if (it) SuperQuiet.start(ctx) else SuperQuiet.stop()
        }

        Text("Intensità: ${intensity.roundToInt()}%", fontWeight = FontWeight.SemiBold)
        Slider(value = intensity, onValueChange = { intensity = it; SuperQuiet.intensity = it; SuperQuiet.apply() },
            valueRange = 0f..100f)
        Text("Parti basso e alza finché i rumori esterni spariscono. Se lo senti troppo, è troppo alto.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("Cosa vuoi coprire", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SuperQuiet.Target.entries.forEach { t ->
                Choice(t.label, target == t) { target = t; SuperQuiet.target = t; SuperQuiet.apply(force = true) }
            }
        }
        Text(target.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SwitchRow("Adattivo (segue il rumore intorno a te)", adaptive,
            "Il microfono del telefono misura solo quanto è rumoroso l'ambiente e alza o abbassa il mascheramento da solo.") {
            if (it && !hasMic()) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            else { adaptive = it; SuperQuiet.setAdaptive(ctx, it) }
        }
        if (adaptive && on) Text("Rumore ambiente: ${amb?.let { "${it.roundToInt()} dB" } ?: "misuro…"}", fontSize = 13.sp)

        Text("Per il massimo isolamento: cuscinetti ben aderenti (niente occhiali o capelli sotto), e musica con " +
            "EQ \"Bassi puliti\" o \"Equilibrato\" a volume moderato.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
