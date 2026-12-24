package app.y8control

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.jieli.jl_bt_ota.constant.StateCode
import com.jieli.jl_bt_ota.impl.BluetoothOTAManager
import com.jieli.jl_bt_ota.interfaces.IUpgradeCallback
import com.jieli.jl_bt_ota.model.BluetoothOTAConfigure
import com.jieli.jl_bt_ota.model.base.BaseError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Aggiornamento firmware con la libreria ufficiale JieLi (jl_bt_ota, Apache 2.0),
 * usando la connessione BLE già aperta da Y8 Control (canale RCSP AE01/AE02).
 */
object Ota {
    const val OFFICIAL_URL = "https://app1.1mii.com/files/20250827/c21b952916c140b2a6813472cbf1905b.ufw"
    const val OFFICIAL_MD5 = "2677d23b1fa4c8bd6adf21fbcdf833a9"
    const val OFFICIAL_VERSION = "2.7.5"

    data class State(
        val file: String? = null,       // percorso del .ufw pronto
        val fileInfo: String = "nessun file",
        val running: Boolean = false,
        val progress: Float = 0f,       // 0..100
        val phase: String = "",
        val result: String? = null,
        val downloading: Boolean = false,
    )

    val state = MutableStateFlow(State())
    @Volatile var waitingReconnect = false
    private val main = Handler(Looper.getMainLooper())
    private var manager: Manager? = null

    private fun set(f: (State) -> State) = state.update(f)
    private fun log(s: String) = Headset.log("FW: $s")

    // ---------------- file ----------------

    private fun md5(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        f.inputStream().use { ins ->
            val buf = ByteArray(8192)
            while (true) { val r = ins.read(buf); if (r <= 0) break; md.update(buf, 0, r) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Scarica il firmware ufficiale dal server 1Mii e ne verifica l'MD5 */
    fun downloadOfficial(ctx: Context) {
        if (state.value.downloading) return
        set { it.copy(downloading = true, fileInfo = "download in corso…") }
        Thread {
            val out = File(ctx.filesDir, "Y8plus_$OFFICIAL_VERSION.ufw")
            try {
                val c = URL(OFFICIAL_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.inputStream.use { ins -> out.outputStream().use { ins.copyTo(it) } }
                val m = md5(out)
                if (m != OFFICIAL_MD5) {
                    out.delete()
                    set { it.copy(downloading = false, file = null, fileInfo = "MD5 errato: file corrotto, riprova") }
                    log("MD5 errato ($m)")
                } else {
                    set { it.copy(downloading = false, file = out.absolutePath,
                        fileInfo = "ufficiale $OFFICIAL_VERSION · ${out.length() / 1024} KB · MD5 verificato ✔") }
                    log("firmware $OFFICIAL_VERSION scaricato e verificato")
                }
            } catch (e: Exception) {
                set { it.copy(downloading = false, fileInfo = "download fallito: ${e.message}") }
                log("download fallito: ${e.message}")
            }
        }.start()
    }

    /** Copia un .ufw scelto dall'utente nella cartella privata dell'app */
    fun importFile(ctx: Context, uri: Uri) {
        try {
            val out = File(ctx.filesDir, "scelto.ufw")
            ctx.contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
            val m = md5(out)
            val tag = if (m == OFFICIAL_MD5) " · è il firmware ufficiale $OFFICIAL_VERSION ✔" else " · MD5 $m (non verificato)"
            set { it.copy(file = out.absolutePath, fileInfo = "${out.length() / 1024} KB$tag") }
        } catch (e: Exception) {
            set { it.copy(fileInfo = "lettura file fallita: ${e.message}") }
        }
    }

    // ---------------- aggiornamento ----------------

    private class Manager(ctx: Context, auth: Boolean) : BluetoothOTAManager(ctx) {
        init {
            val opt = BluetoothOTAConfigure()
            opt.setPriority(BluetoothOTAConfigure.PREFER_BLE)
            opt.setUseReconnect(false)
            opt.setUseAuthDevice(auth)
            opt.setNeedChangeMtu(false)
            opt.setUseJLServer(false)
            configure(opt)
        }

        override fun getConnectedDevice(): BluetoothDevice? = Headset.currentDevice()
        override fun getConnectedBluetoothGatt(): BluetoothGatt? = Headset.currentGatt()
        override fun connectBluetoothDevice(device: BluetoothDevice?) { /* la riconnessione la fa Headset */ }
        override fun disconnectBluetoothDevice(device: BluetoothDevice?) { /* non chiudiamo la connessione */ }
        override fun sendDataToDevice(device: BluetoothDevice?, data: ByteArray?): Boolean {
            if (data == null) return false
            val copy = data.copyOf()
            Handler(Looper.getMainLooper()).post { Headset.sendRcsp(copy) }
            return true
        }
    }

    /** Dati ricevuti su AE02 durante l'aggiornamento */
    fun onDeviceData(data: ByteArray) {
        val m = manager ?: return
        try { m.onReceiveDeviceData(Headset.currentDevice(), data) }
        catch (e: Throwable) { finish("✖ Errore nei dati: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun attach(m: Manager) {
        val dev = Headset.currentDevice() ?: return
        m.onBtDeviceConnection(dev, StateCode.CONNECTION_OK)
        m.onMtuChanged(Headset.currentGatt(), Headset.mtu, BluetoothGatt.GATT_SUCCESS)
    }

    /** Chiamata da Headset quando la connessione si ristabilisce durante/dopo l'aggiornamento */
    fun onReconnected() {
        val m = manager
        if (m != null && waitingReconnect) {
            log("riconnesse, riprendo")
            waitingReconnect = false
            attach(m)
        } else if (m == null) {
            waitingReconnect = false
            Headset.otaMode = false
            Headset.refreshAll()
        }
    }

    fun start(ctx: Context, auth: Boolean) {
        val path = state.value.file
        if (path == null) { set { it.copy(result = "Prima scarica o scegli il file .ufw") }; return }
        if (Headset.state.value.conn != Conn.CONNECTED || Headset.currentDevice() == null) {
            set { it.copy(result = "Cuffie non connesse") }; return
        }
        if (state.value.running) return
        HearingAid.stop(); SoundEngine.stop()
        Headset.otaMode = true
        val m = try {
            Manager(ctx.applicationContext, auth).also { manager = it; attach(it); it.bluetoothOption.setFirmwareFilePath(path) }
        } catch (e: Throwable) {
            finish("✖ La libreria JieLi non si avvia: ${e.javaClass.simpleName}: ${e.message}")
            return
        }
        set { it.copy(running = true, progress = 0f, phase = "avvio…", result = null) }
        log("avvio aggiornamento (autenticazione ${if (auth) "sì" else "no"}, MTU ${Headset.mtu})")
        main.postDelayed({
          try {
            m.startOTA(object : IUpgradeCallback {
                override fun onStartOTA() = main.post { set { it.copy(phase = "preparazione") }; log("iniziato") }.let {}

                override fun onNeedReconnect(addr: String?, isNewReconnectWay: Boolean) = main.post {
                    waitingReconnect = true
                    set { it.copy(phase = "riavvio delle cuffie, riconnessione…") }
                    log("le cuffie chiedono di riconnettersi ($addr)")
                }.let {}

                override fun onProgress(type: Int, progress: Float) = main.post {
                    set { it.copy(progress = progress, phase = if (type == 0) "verifica" else "invio firmware") }
                }.let {}

                override fun onStopOTA() = main.post { finish("✔ Aggiornamento completato. Le cuffie si riavviano.") }.let {}
                override fun onCancelOTA() = main.post { finish("Aggiornamento annullato") }.let {}
                override fun onError(error: BaseError?) = main.post {
                    finish("✖ Errore ${error?.subCode ?: ""}: ${error?.message ?: "sconosciuto"}" +
                        if (auth) "  (se è un errore di autenticazione, riprova senza)" else "")
                }.let {}
            })
          } catch (e: Throwable) {
            finish("✖ Errore all'avvio: ${e.javaClass.simpleName}: ${e.message}")
          }
        }, 500)
    }

    fun cancel() { manager?.let { if (it.isOTA) it.cancelOTA() } }

    private fun finish(msg: String) {
        log(msg)
        set { it.copy(running = false, result = msg) }
        try { manager?.release() } catch (_: Exception) {}
        manager = null
        waitingReconnect = false
        Headset.otaMode = false
        main.postDelayed({ Headset.reconnect() }, 3000)
    }
}
