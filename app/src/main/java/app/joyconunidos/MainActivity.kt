package app.joyconunidos

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.OutputStream
import kotlin.math.abs
import rikka.shizuku.Shizuku

/**
 * Paso 2d: probamos el control virtual con un "ayudante" lanzado por Shizuku.
 * Botón 1: inicia el ayudante. Botones 2-6: le mandan órdenes.
 */
class MainActivity : Activity(), InputManager.InputDeviceListener {

    private lateinit var inputManager: InputManager
    private lateinit var statusText: TextView
    private lateinit var devicesText: TextView
    private lateinit var eventsText: TextView
    private val lines = ArrayDeque<String>()
    private val handler = Handler(Looper.getMainLooper())

    private var helperProcess: Process? = null
    private var helperOut: OutputStream? = null
    private var helperReady = false
    private var rawOn = false

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                status("Permiso de Shizuku concedido.")
                startHelper()
            } else {
                status("Permiso de Shizuku denegado.")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inputManager = getSystemService(InputManager::class.java)
        Shizuku.addRequestPermissionResultListener(permissionListener)

        val margin = (16 * resources.displayMetrics.density).toInt()

        statusText = TextView(this).apply {
            textSize = 13f
            text = "Pulsa el botón 1 para empezar."
            setPadding(0, margin / 2, 0, margin / 2)
        }
        devicesText = TextView(this).apply { textSize = 14f }
        eventsText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            text = "(sin eventos todavía)"
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin, margin, margin)
            addView(title("Paso 2: control virtual"))
            addView(button("1. Conectar con Shizuku") { connectShizuku() })
            addView(button("2. Diagnóstico y crear control virtual") { send("SETUP") })
            addView(button("3. Probar: pulsar A y mover stick") { testVirtualPad() })
            addView(button("4. Quitar control virtual") { send("DESTROY") })
            addView(button("5. Ver teclas y ejes de los Joy-Con") { send("INFO") })
            addView(button("6. Visor de eventos crudos (on/off)") { toggleRaw() })
            addView(statusText)
            addView(title("Controles detectados").apply { setPadding(0, margin, 0, 0) })
            addView(devicesText)
            addView(title("Eventos recientes").apply { setPadding(0, margin, 0, 0) })
            addView(eventsText)
        }

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        refreshDevices()
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        stopHelper()
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevices()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDevices()

    // ---- Shizuku y ayudante ----

    private fun connectShizuku() {
        if (!Shizuku.pingBinder()) {
            status("Shizuku no está en ejecución. Ábrelo e inícialo primero.")
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            status("Pidiendo permiso a Shizuku…")
            Shizuku.requestPermission(REQUEST_CODE)
            return
        }
        startHelper()
    }

    // Shizuku ya no ofrece newProcess de forma pública; lo llamamos por reflexión.
    private fun newShizukuProcess(cmd: Array<String>): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        m.isAccessible = true
        return m.invoke(null, cmd, null, null) as Process
    }

    private fun startHelper() {
        if (helperProcess != null && helperReady) {
            status("Ya estás conectado. Sigue con el botón 2.")
            return
        }
        stopHelper()
        status("Iniciando el ayudante con Shizuku…")
        val apk = applicationInfo.sourceDir
        Thread {
            try {
                val cmd = "CLASSPATH='$apk' exec app_process /system/bin app.joyconunidos.Helper"
                val p = newShizukuProcess(arrayOf("sh", "-c", cmd))
                helperProcess = p
                helperOut = p.outputStream
                Thread {
                    try {
                        p.inputStream.bufferedReader().forEachLine { l ->
                            runOnUiThread { onHelperLine(l) }
                        }
                    } catch (_: Exception) {
                    }
                    runOnUiThread { onHelperClosed(p) }
                }.start()
                Thread {
                    try {
                        p.errorStream.bufferedReader().forEachLine { l ->
                            runOnUiThread { log("ERR $l") }
                        }
                    } catch (_: Exception) {
                    }
                }.start()
            } catch (e: Throwable) {
                runOnUiThread {
                    status("No se pudo iniciar el ayudante: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }.start()
        handler.postDelayed({
            if (!helperReady) {
                status("El ayudante no respondió en 8 segundos. Mira las líneas ERR en 'Eventos recientes' y cuéntame.")
            }
        }, 8000)
    }

    private fun stopHelper() {
        try {
            helperOut?.write("QUIT\n".toByteArray())
            helperOut?.flush()
        } catch (_: Exception) {
        }
        try {
            helperProcess?.destroy()
        } catch (_: Exception) {
        }
        helperProcess = null
        helperOut = null
        helperReady = false
        rawOn = false
    }

    private fun onHelperLine(line: String) {
        val text = line.replace("\\n", "\n")
        when {
            text.startsWith("RAW ") -> log(text)
            text.startsWith("READY") -> {
                helperReady = true
                status("Ayudante listo (${text.removePrefix("READY ").trim()}). Sigue con el botón 2.")
            }
            else -> status(text)
        }
    }

    private fun onHelperClosed(p: Process) {
        if (helperProcess === p) {
            helperProcess = null
            helperOut = null
            helperReady = false
            rawOn = false
            status("El ayudante se cerró. Pulsa el botón 1 para iniciarlo de nuevo.")
        }
    }

    private fun send(cmd: String): Boolean {
        val out = helperOut
        if (out == null || !helperReady) {
            status("Primero pulsa el botón 1 y espera a que diga 'Ayudante listo'.")
            return false
        }
        return try {
            out.write((cmd + "\n").toByteArray())
            out.flush()
            true
        } catch (e: Exception) {
            status("Error al enviar al ayudante: ${e.message}")
            false
        }
    }

    private fun testVirtualPad() {
        // Botón A pulsado y stick izquierdo a la derecha; a los 300 ms se suelta.
        if (!send("REPORT 1 0 255 128 128 128")) return
        handler.postDelayed({ send("REPORT 0 0 128 128 128 128") }, 300)
        status("Enviado: botón A + stick a la derecha. Mira 'Eventos recientes'.")
    }

    private fun toggleRaw() {
        if (rawOn) {
            if (send("RAW_STOP")) rawOn = false
        } else {
            if (send("RAW_START")) rawOn = true
        }
    }

    // ---- Interfaz y detector de controles ----

    private fun status(msg: String) {
        statusText.text = msg
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun isGamepad(source: Int): Boolean =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    private fun refreshDevices() {
        val sb = StringBuilder()
        var count = 0
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (!isGamepad(d.sources)) continue
            count++
            sb.append("• ${d.name}\n")
            sb.append(
                "   id=${d.id}  vendor=0x${d.vendorId.toString(16)}" +
                    "  producto=0x${d.productId.toString(16)}\n"
            )
        }
        if (count == 0) {
            sb.append("Ninguno. Empareja los Joy-Con en Ajustes > Bluetooth.")
        }
        devicesText.text = sb.toString()
    }

    private fun log(line: String) {
        if (lines.size >= 14) lines.removeFirst()
        lines.addLast(line)
        eventsText.text = lines.joinToString("\n")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isGamepad(event.source)) {
            if (event.repeatCount == 0) {
                val flecha = if (event.action == KeyEvent.ACTION_DOWN) "↓" else "↑"
                val nombre = event.device?.name ?: "?"
                log("$nombre (id ${event.deviceId}) $flecha ${KeyEvent.keyCodeToString(event.keyCode)}")
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (isGamepad(event.source) && event.action == MotionEvent.ACTION_MOVE) {
            val device = event.device
            val sb = StringBuilder("${device?.name ?: "?"} (id ${event.deviceId})")
            var algo = false
            for (range in device?.motionRanges ?: emptyList()) {
                val valor = event.getAxisValue(range.axis)
                if (abs(valor) > 0.3f) {
                    sb.append("  ${MotionEvent.axisToString(range.axis)}=${"%.2f".format(valor)}")
                    algo = true
                }
            }
            if (algo) log(sb.toString())
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    companion object {
        private const val REQUEST_CODE = 1001
    }
}
