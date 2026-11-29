package app.joyconunidos

import android.app.Activity
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/**
 * Paso 1: detector de controles.
 * Muestra qué controles ve Android y qué botones/sticks manda cada uno.
 * Todavía NO combina los Joy-Con: sirve para comprobar que los dos
 * aparecen a la vez y cómo se identifican.
 */
class MainActivity : Activity(), InputManager.InputDeviceListener {

    private lateinit var inputManager: InputManager
    private lateinit var devicesText: TextView
    private lateinit var eventsText: TextView
    private val lines = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inputManager = getSystemService(InputManager::class.java)

        val pad = (16 * resources.displayMetrics.density).toInt()

        devicesText = TextView(this).apply { textSize = 14f }
        eventsText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            text = "(sin eventos todavía)"
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(title("Controles detectados"))
            addView(devicesText)
            addView(title("Eventos recientes").apply { setPadding(0, pad, 0, 0) })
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

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevices()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDevices()

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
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
}
