package app.joyconunidos

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lógica que corre dentro del "ayudante" (proceso con permisos de shell):
 * - crea un control virtual escribiendo en /dev/uhid;
 * - lee los eventos crudos de los Joy-Con en /dev/input para diagnóstico.
 */
class PadCore {

    private var uhid: RandomAccessFile? = null
    private val lock = Any()
    private val buf = ByteArray(EVENT_SIZE)

    @Volatile
    private var rawGen = 0

    fun diagnose(): String {
        val sb = StringBuilder()
        sb.append("Ayudante con uid=${android.os.Process.myUid()} (2000 = shell)\n")
        for (path in listOf("/dev/uhid", "/dev/uinput")) {
            val f = File(path)
            sb.append("$path: existe=${f.exists()} escribible=${f.canWrite()}\n")
        }
        return sb.toString()
    }

    // ---------------- Control virtual ----------------

    fun createPad(): String = synchronized(lock) { doCreate() }

    private fun doCreate(): String {
        if (uhid != null) return "El control virtual ya existe."
        return try {
            val file = RandomAccessFile("/dev/uhid", "rw")
            clearBuf()
            putInt(0, UHID_CREATE2)
            val name = NAME.toByteArray()
            System.arraycopy(name, 0, buf, 4, minOf(name.size, 127))
            putShort(260, DESCRIPTOR.size)   // tamaño del descriptor
            putShort(262, 3)                 // bus USB
            putInt(264, 0x1209)              // vendor (de prueba)
            putInt(268, 0x0001)              // producto (de prueba)
            putInt(272, 1)                   // versión
            putInt(276, 0)                   // país
            System.arraycopy(DESCRIPTOR, 0, buf, 280, DESCRIPTOR.size)
            file.write(buf)
            uhid = file
            startDrainThread(file)
            "OK: control virtual creado. Debe aparecer en 'Controles detectados'."
        } catch (e: Exception) {
            "ERROR al crear el control: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // Formato del reporte (7 bytes): 2 de botones, 1 de cruceta, 4 de ejes (X, Y, Z, Rz).
    fun sendReport(buttons: Int, hat: Int, x: Int, y: Int, z: Int, rz: Int) {
        synchronized(lock) {
            val f = uhid ?: return
            clearBuf()
            putInt(0, UHID_INPUT2)
            putShort(4, 7)
            buf[6] = buttons.toByte()
            buf[7] = (buttons shr 8).toByte()
            buf[8] = (hat and 0x0F).toByte()
            buf[9] = x.toByte()
            buf[10] = y.toByte()
            buf[11] = z.toByte()
            buf[12] = rz.toByte()
            try {
                f.write(buf)
            } catch (_: Exception) {
            }
        }
    }

    fun destroyPad() {
        synchronized(lock) {
            val f = uhid ?: return
            try {
                clearBuf()
                putInt(0, UHID_DESTROY)
                f.write(buf)
            } catch (_: Exception) {
            }
            try {
                f.close()
            } catch (_: Exception) {
            }
            uhid = null
        }
    }

    // El sistema manda avisos por /dev/uhid; los leemos y descartamos para que no se acumulen.
    private fun startDrainThread(file: RandomAccessFile) {
        Thread {
            val tmp = ByteArray(EVENT_SIZE)
            try {
                while (file.read(tmp) >= 0) {
                    // nada que hacer
                }
            } catch (_: Exception) {
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    // ---------------- Diagnóstico de los Joy-Con ----------------

    private class Dev(val name: String, val path: String, val text: String)

    /** Busca los Joy-Con con el comando getevent (este teléfono no deja leer /proc/bus/input/devices). */
    private fun joyconDevices(): List<Dev> {
        val p = ProcessBuilder("getevent", "-pl").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor()
        val devs = ArrayList<Dev>()
        for (part in out.split(Regex("(?m)^add device \\d+: "))) {
            val path = Regex("^(/dev/input/event\\d+)").find(part)?.groupValues?.get(1) ?: continue
            val name = Regex("name:\\s+\"(.*)\"").find(part)?.groupValues?.get(1) ?: continue
            if (name.contains("Joy-Con", ignoreCase = true)) devs.add(Dev(name, path, part.trim()))
        }
        return devs
    }

    /** Lista los Joy-Con y qué teclas y ejes declara el sistema para cada uno. */
    fun inputInfo(): String {
        return try {
            val devs = joyconDevices()
            if (devs.isEmpty()) {
                "No encontré Joy-Con conectados."
            } else {
                val sb = StringBuilder()
                sb.append("Dispositivos: ")
                sb.append(devs.joinToString(", ") { "${it.name} [${it.path.substringAfterLast('/')}]" })
                sb.append("\n")
                for (d in devs) {
                    if (d.name.contains("IMU", ignoreCase = true)) continue
                    sb.append("\n")
                    sb.append(d.text.replace(Regex("\\s*input props:[\\s\\S]*"), ""))
                    sb.append("\n")
                }
                sb.toString()
            }
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** Empieza a leer los eventos crudos de cada Joy-Con; cada evento se entrega con [emit]. */
    fun startRaw(emit: (String) -> Unit): String {
        val gen = ++rawGen
        return try {
            var n = 0
            for (d in joyconDevices()) {
                if (d.name.contains("IMU", ignoreCase = true)) continue
                val label = when {
                    d.name.contains("Left", ignoreCase = true) -> "L"
                    d.name.contains("Right", ignoreCase = true) -> "R"
                    else -> d.name
                }
                startReader(label, d.path, gen, emit)
                n++
            }
            if (n == 0) {
                "No encontré Joy-Con conectados."
            } else {
                "Visor crudo activo en $n dispositivo(s). Pulsa botones en los Joy-Con."
            }
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    fun stopRaw() {
        rawGen++
    }

    private fun startReader(label: String, path: String, gen: Int, emit: (String) -> Unit) {
        Thread {
            val size = if (android.os.Process.is64Bit()) 24 else 16
            val off = size - 8                      // después de la marca de tiempo
            val b = ByteArray(size)
            val last = HashMap<Int, Int>()
            try {
                FileInputStream(path).use { input ->
                    while (rawGen == gen) {
                        var got = 0
                        while (got < size) {
                            val r = input.read(b, got, size - got)
                            if (r < 0) return@Thread
                            got += r
                        }
                        if (rawGen != gen) return@Thread
                        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                        val type = bb.getShort(off).toInt() and 0xFFFF
                        val code = bb.getShort(off + 2).toInt() and 0xFFFF
                        val value = bb.getInt(off + 4)
                        if (type == 1) {                       // botón
                            emit("$label KEY ${KEY_NAMES[code] ?: ("0x" + code.toString(16))}=$value")
                        } else if (type == 3) {                // eje
                            val prev = last[code] ?: Int.MIN_VALUE
                            val esCruceta = code == 0x10 || code == 0x11
                            if (esCruceta || prev == Int.MIN_VALUE || Math.abs(value - prev) >= 3000) {
                                last[code] = value
                                emit("$label ABS ${ABS_NAMES[code] ?: ("0x" + code.toString(16))}=$value")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                emit("$label ERROR leyendo $path: ${e.javaClass.simpleName}: ${e.message}")
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    // ---------------- Utilidades ----------------

    private fun clearBuf() = java.util.Arrays.fill(buf, 0.toByte())

    private fun putInt(off: Int, v: Int) {
        buf[off] = v.toByte()
        buf[off + 1] = (v shr 8).toByte()
        buf[off + 2] = (v shr 16).toByte()
        buf[off + 3] = (v shr 24).toByte()
    }

    private fun putShort(off: Int, v: Int) {
        buf[off] = v.toByte()
        buf[off + 1] = (v shr 8).toByte()
    }

    companion object {
        private const val EVENT_SIZE = 4376   // tamaño de struct uhid_event
        private const val UHID_DESTROY = 1
        private const val UHID_CREATE2 = 11
        private const val UHID_INPUT2 = 12
        private const val NAME = "JoyCon Unidos (prueba)"

        private val KEY_NAMES = mapOf(
            0x130 to "BTN_A", 0x131 to "BTN_B", 0x132 to "BTN_C", 0x133 to "BTN_X",
            0x134 to "BTN_Y", 0x135 to "BTN_Z", 0x136 to "BTN_TL", 0x137 to "BTN_TR",
            0x138 to "BTN_TL2", 0x139 to "BTN_TR2", 0x13a to "BTN_SELECT", 0x13b to "BTN_START",
            0x13c to "BTN_MODE", 0x13d to "BTN_THUMBL", 0x13e to "BTN_THUMBR",
            0x220 to "DPAD_UP", 0x221 to "DPAD_DOWN", 0x222 to "DPAD_LEFT", 0x223 to "DPAD_RIGHT"
        )

        private val ABS_NAMES = mapOf(
            0x00 to "X", 0x01 to "Y", 0x02 to "Z", 0x03 to "RX", 0x04 to "RY", 0x05 to "RZ",
            0x10 to "HAT0X", 0x11 to "HAT0Y"
        )

        // Descriptor HID: control con 16 botones, cruceta, 2 sticks (X/Y y Z/Rz).
        private val DESCRIPTOR: ByteArray = intArrayOf(
            0x05, 0x01,             // Usage Page (Generic Desktop)
            0x09, 0x05,             // Usage (Game Pad)
            0xA1, 0x01,             // Collection (Application)
            0x05, 0x09,             //   Usage Page (Button)
            0x19, 0x01,             //   Usage Minimum (1)
            0x29, 0x10,             //   Usage Maximum (16)
            0x15, 0x00,             //   Logical Minimum (0)
            0x25, 0x01,             //   Logical Maximum (1)
            0x75, 0x01,             //   Report Size (1)
            0x95, 0x10,             //   Report Count (16)
            0x81, 0x02,             //   Input (Data, Variable, Absolute)
            0x05, 0x01,             //   Usage Page (Generic Desktop)
            0x09, 0x39,             //   Usage (Hat switch)
            0x15, 0x01,             //   Logical Minimum (1)
            0x25, 0x08,             //   Logical Maximum (8)
            0x35, 0x00,             //   Physical Minimum (0)
            0x46, 0x3B, 0x01,       //   Physical Maximum (315)
            0x65, 0x14,             //   Unit (grados)
            0x75, 0x04,             //   Report Size (4)
            0x95, 0x01,             //   Report Count (1)
            0x81, 0x42,             //   Input (Data, Variable, Absolute, Null state)
            0x65, 0x00,             //   Unit (ninguna)
            0x75, 0x04,             //   Report Size (4)
            0x95, 0x01,             //   Report Count (1)
            0x81, 0x03,             //   Input (Constant) relleno
            0x05, 0x01,             //   Usage Page (Generic Desktop)
            0x09, 0x30,             //   Usage (X)
            0x09, 0x31,             //   Usage (Y)
            0x09, 0x32,             //   Usage (Z)
            0x09, 0x35,             //   Usage (Rz)
            0x15, 0x00,             //   Logical Minimum (0)
            0x26, 0xFF, 0x00,       //   Logical Maximum (255)
            0x35, 0x00,             //   Physical Minimum (0)
            0x46, 0xFF, 0x00,       //   Physical Maximum (255)
            0x75, 0x08,             //   Report Size (8)
            0x95, 0x04,             //   Report Count (4)
            0x81, 0x02,             //   Input (Data, Variable, Absolute)
            0xC0                    // End Collection
        ).map { it.toByte() }.toByteArray()
    }
}
