package app.y8control

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * "Super silenzio": ANC delle cuffie al massimo disponibile + mascheramento sonoro calibrato.
 * L'ANC hardware non ha livelli regolabili; il mascheramento copre ciò che l'ANC lascia passare.
 * In modalità adattiva il microfono del telefono misura solo il LIVELLO del rumore ambientale
 * (non ricostruisce il suono, quindi il ritardo Bluetooth non conta) e il volume segue l'ambiente.
 */
object SuperQuiet {
    enum class Target(val label: String, val kind: SoundEngine.Kind, val hint: String) {
        VOICES("Voci / ufficio", SoundEngine.Kind.VOICE_MASK, "Copre chiacchiere, tastiere, TV: la zona dove l'ANC è più debole."),
        RUMBLE("Traffico / aereo / treno", SoundEngine.Kind.BROWN, "Rinforza i bassi del rombo che l'ANC già attenua."),
        ALL("Tutto (rumore rosa)", SoundEngine.Kind.PINK, "Copertura uniforme su tutte le frequenze."),
        RAIN("Pioggia", SoundEngine.Kind.RAIN, "Più naturale da ascoltare a lungo."),
        OCEAN("Onde del mare", SoundEngine.Kind.OCEAN, "Rilassante, va e viene lentamente."),
    }

    @Volatile var intensity = 40f            // 0..100 %
    @Volatile var target = Target.VOICES
    @Volatile var adaptive = false

    val running = MutableStateFlow(false)
    val ambientDb = MutableStateFlow<Float?>(null)   // rumore misurato dal microfono (dB relativi)
    val appliedDb = MutableStateFlow<Float?>(null)   // volume del mascheramento applicato
    @Volatile var metering = false
        private set

    private var meterThread: Thread? = null
    @Volatile private var stopMeter = false
    private var lastApplied = Double.NaN

    /** Volume del mascheramento in dBFS: intensità → -72..-25 dB, più correzione adattiva */
    private fun level(): Double {
        var l = -72.0 + intensity.coerceIn(0f, 100f) / 100.0 * 47.0
        val amb = ambientDb.value
        if (adaptive && amb != null) {
            // riferimento: ambiente "normale" ≈ -50 dB; ogni 10 dB in più alza il mascheramento di 6 dB
            l += ((amb + 50.0) * 0.6).coerceIn(-15.0, 12.0)
        }
        return l.coerceIn(-80.0, -22.0)
    }

    fun apply(force: Boolean = false) {
        if (!running.value) return
        val l = level()
        if (!force && !lastApplied.isNaN() && abs(l - lastApplied) < 0.5) return
        lastApplied = l
        val v = SoundEngine.Voice(true, target.kind, 1000.0, l)
        SoundEngine.set(v, v)
        appliedDb.value = l.toFloat()
    }

    fun start(ctx: Context) {
        if (Headset.state.value.conn == Conn.CONNECTED) Headset.setAnc(1)   // ANC al massimo disponibile
        running.value = true
        lastApplied = Double.NaN
        SoundEngine.stopAtMillis = 0
        apply(force = true)
        SoundEngine.start()
        if (adaptive) startMeter(ctx)
        Headset.log("Super silenzio attivo: ${target.label}, intensità ${intensity.toInt()}%${if (adaptive) ", adattivo" else ""}")
    }

    fun stop() {
        stopMeterThread()
        SoundEngine.stop()
        running.value = false
        appliedDb.value = null
    }

    fun setAdaptive(ctx: Context, on: Boolean) {
        adaptive = on
        if (!running.value) return
        if (on) startMeter(ctx) else { stopMeterThread(); ambientDb.value = null; apply(force = true) }
    }

    // ---------------- misura del rumore ambientale ----------------

    @SuppressLint("MissingPermission")
    private fun startMeter(ctx: Context) {
        if (metering) return
        stopMeter = false
        metering = true
        HeadsetService.start(ctx, HeadsetService.ACTION_REFRESH_FG)
        meterThread = Thread({
            val fs = 16000
            val n = fs / 10   // 100 ms
            val am = ctx.getSystemService(AudioManager::class.java)
            var rec: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(fs, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val r = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)   // senza controllo automatico del guadagno
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(fs)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, n * 4))
                    .build()
                rec = r
                am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { r.setPreferredDevice(it) }
                r.startRecording()
                val buf = ShortArray(n)
                var smooth = Double.NaN
                while (!stopMeter) {
                    val got = r.read(buf, 0, n)
                    if (got <= 0) continue
                    var sum = 0.0
                    for (i in 0 until got) { val x = buf[i] / 32768.0; sum += x * x }
                    val db = 20 * log10(sqrt(sum / got) + 1e-9)
                    // salita rapida, discesa lenta: evita che il mascheramento "pompi"
                    smooth = if (smooth.isNaN()) db else if (db > smooth) smooth * 0.7 + db * 0.3 else smooth * 0.95 + db * 0.05
                    ambientDb.value = smooth.toFloat()
                    apply()
                    if (!SoundEngine.playing.value && running.value) { running.value = false; break }
                }
            } catch (e: Exception) {
                Headset.log("Super silenzio: microfono non disponibile (${e.message})")
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                rec?.release()
                metering = false
            }
        }, "quiet-meter").also { it.start() }
    }

    private fun stopMeterThread() {
        stopMeter = true
        meterThread?.join(400)
        meterThread = null
        metering = false
    }
}
