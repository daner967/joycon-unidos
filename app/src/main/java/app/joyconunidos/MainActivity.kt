package app.joyconunidos

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import rikka.shizuku.Shizuku

/**
 * Paso 2: experimento del control virtual.
 * Objetivo: comprobar si, con Shizuku, podemos crear un control virtual en tu teléfono.
 * Si funciona, aparecerá en "Controles detectados" y reaccionará a la prueba.
 */
class MainActivity : Activity(), InputManager.InputDeviceListener {

    private lateinit var inputManager: InputManager
    private lateinit var statusText: TextView
    private lateinit var devicesText: TextView
    private lateinit var eventsText: TextView
    private val lines = ArrayDeque<String>()
    private val handler = Handler(Looper.getMainLooper())

    private var service: IUserService? = null
    private var rawOn = false

    private val rawPoller = object : Runnable {
        override fun run() {
            val s = service
            if (rawOn && s != null) {
                try {
                    val text = s.rawEvents()
                    if (text.isNotEmpty()) {
                        text.trimEnd().split("\n").forEach { log("RAW $it") }
                    }
                } catch (_: Exception) {
                }
                handler.postDelayed(this, 200)
            }
        }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, VirtualPadService::class.java.name))
            .daemon(false)
            .processNameSuffix("pad")
            .version(1)
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                status("Permiso de Shizuku concedido.")
                bindService()
            } else {
                status("Permiso de Shizuku denegado.")
            }
        }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IUserService.Stub.asInterface(binder)
            runOnUiThread { status("Servicio de Shizuku conectado. Sigue con el botón 2.") }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            runOnUiThread { status("Servicio de Shizuku desconectado.") }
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
            addView(button("2. Diagnóstico y crear control virtual") { createVirtualPad() })
            addView(button("3. Probar: pulsar A y mover stick") { testVirtualPad() })
            addView(button("4. Quitar control virtual") { removeVirtualPad() })
            addView(button("5. Ver teclas y ejes de los Joy-Con") { showJoyconInfo() })
            addView(button("6. Visor de eventos crudos (on/off)") { toggleRaw() })
            addView(button("7. Diagnóstico por comandos (sin servicio)") { runDiagnostics() })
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
        if (service != null) {
            try {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            } catch (_: Exception) {
            }
        }
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevices()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDevices()

    // ---- Shizuku y control virtual ----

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
        bindService()
    }

    private fun bindService() {
        if (service != null) {
            status("Ya estás conectado. Sigue con el botón 2.")
            return
        }
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
            status("Shizuku v${Shizuku.getVersion()} (uid ${Shizuku.getUid()}). Conectando con el servicio…")
            handler.postDelayed({
                if (service == null) {
                    status("Sigue sin conectar tras 8 segundos. Pulsa el botón 7 y cuéntame qué sale.")
                }
            }, 8000)
        } catch (e: Throwable) {
            status("No se pudo conectar: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun createVirtualPad() {
        val s = service ?: return status("Primero pulsa el botón 1.")
        try {
            status(s.diagnose() + "\n" + s.createPad())
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    private fun testVirtualPad() {
        val s = service ?: return status("Primero pulsa el botón 1.")
        try {
            // Botón A pulsado y stick izquierdo a la derecha.
            s.sendReport(0x0001, 0, 255, 128, 128, 128)
            handler.postDelayed({
                try {
                    s.sendReport(0, 0, 128, 128, 128, 128)
                } catch (_: Exception) {
                }
            }, 300)
            status("Enviado: botón A + stick a la derecha. Mira 'Eventos recientes'.")
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    private fun removeVirtualPad() {
        val s = service ?: return status("Primero pulsa el botón 1.")
        try {
            s.destroyPad()
            status("Control virtual eliminado.")
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    // Ejecuta un comando como usuario "shell" a través de Shizuku, sin usar el servicio.
    private fun runShell(command: String): String {
        return try {
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            m.isAccessible = true
            val p = m.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            p.waitFor()
            (out + err).take(3500)
        } catch (e: Throwable) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun runDiagnostics() {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            status("Primero pulsa el botón 1 y concede el permiso a Shizuku.")
            return
        }
        status("Ejecutando diagnóstico…")
        Thread {
            val cmd = "echo '== quién soy =='; id; " +
                "echo '== dispositivos virtuales =='; ls -l /dev/uhid /dev/uinput 2>&1; " +
                "echo '== registro del sistema =='; " +
                "logcat -d -t 800 2>&1 | grep -iE -A6 'FATAL EXCEPTION|shizuku|joyconunidos' | tail -n 40"
            val out = runShell(cmd)
            runOnUiThread { status(out) }
        }.start()
    }

    private fun showJoyconInfo() {
        val s = service ?: return status("Primero pulsa el botón 1.")
        try {
            status(s.inputInfo())
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    private fun toggleRaw() {
        val s = service ?: return status("Primero pulsa el botón 1.")
        try {
            if (rawOn) {
                rawOn = false
                s.stopRaw()
                status("Visor crudo apagado.")
            } else {
                status(s.startRaw() + " Pulsa botones en los Joy-Con.")
                rawOn = true
                handler.post(rawPoller)
            }
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    // ---- Interfaz y detector de controles (como en el paso 1) ----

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
