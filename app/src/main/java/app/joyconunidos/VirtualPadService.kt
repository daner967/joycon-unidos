package app.joyconunidos

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.system.exitProcess

/**
 * Este código corre en un proceso aparte con permisos de "shell" (lo lanza Shizuku).
 * - Crea un control virtual escribiendo en /dev/uhid.
 * - Lee los eventos crudos de los Joy-Con en /dev/input para diagnóstico.
 */
class VirtualPadService : IUserService.Stub() {

    private var uhid: RandomAccessFile? = null
    private val lock = Any()
    private val buf = ByteArray(EVENT_SIZE)

    private val rawLock = Any()
    private val rawBuf = StringBuilder()
    @Volatile private var rawGen = 0

    override fun destroy() {
        stopRaw()
        destroyPad()
        exitProcess(0)
    }

    override fun exit() = destroy()

    override fun diagnose(): String {
        val sb = StringBuilder()
        sb.append("Proceso con uid=${android.os.Process.myUid()} (2000 = shell)\n")
        for (path in listOf("/dev/uhid", "/dev/uinput")) {
            val f = File(path)
            sb.append("$path: existe=${f.exists()} escribible=${f.canWrite()}\n")
        }
        return sb.toString()
    }

    // ---------------- Control virtual ----------------

    override fun createPad(): String = synchronized(lock) { doCreate() }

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
    override fun sendReport(buttons: Int, hat: Int, x: Int, y: Int, z: Int, rz: Int) {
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

    override fun destroyPad() {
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

    /** Lista qué teclas y ejes declara el sistema para cada Joy-Con. */
    override fun inputInfo(): String {
        return try {
            val sb = StringBuilder()
            for (block in joyconBlocks()) {
                val name = Regex("N: Name=\"(.*)\"").find(block)?.groupValues?.get(1) ?: "?"
                val handlers = Regex("H: Handlers=(.*)").find(block)?.groupValues?.get(1) ?: "?"
                val keys = Regex("B: KEY=(.*)").find(block)?.groupValues?.get(1)
                val abs = Regex("B: ABS=(.*)").find(block)?.groupValues?.get(1)
                sb.append("• $name\n  handlers: $handlers\n")
                sb.append("  teclas: ${decodeBits(keys, KEY_NAMES)}\n")
                sb.append("  ejes: ${decodeBits(abs, ABS_NAMES)}\n")
            }
            if (sb.isEmpty()) "No encontré Joy-Con conectados." else sb.toString()
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun joyconBlocks(): List<String> {
        val text = FileInputStream("/proc/bus/input/devices").bufferedReader().use { it.readText() }
        return text.trim().split("\n\n").filter { it.contains("Vendor=057e", ignoreCase = true) }
    }

    private fun decodeBits(words: String?, names: Map<Int, String>): String {
        if (words.isNullOrBlank()) return "(ninguno)"
        val bits = if (android.os.Process.is64Bit() || android.os.Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()) 64 else 32
        val parts = words.trim().split(" ").reversed()   // la palabra menos significativa va al final
        val out = ArrayList<String>()
        for ((i, w) in parts.withIndex()) {
            val v = java.lang.Long.parseUnsignedLong(w, 16)
            for (b in 0 until bits) {
                if (((v ushr b) and 1L) == 1L) {
                    val code = i * bits + b
                    out.add(names[code] ?: ("0x" + code.toString(16)))
                }
            }
        }
        return out.joinToString(" ")
    }

    /** Empieza a leer los eventos crudos de cada Joy-Con. */
    override fun startRaw(): String {
        val gen = ++rawGen
        synchronized(rawLock) { rawBuf.setLength(0) }
        return try {
            var n = 0
            for (block in joyconBlocks()) {
                val name = Regex("N: Name=\"(.*)\"").find(block)?.groupValues?.get(1) ?: "?"
                val event = Regex("event\\d+").find(block)?.value ?: continue
                val label = when {
                    name.contains("(L)") -> "L"
                    name.contains("(R)") -> "R"
                    else -> name
                }
                startReader(label, "/dev/input/$event", gen)
                n++
            }
            if (n == 0) "No encontré Joy-Con conectados." else "Leyendo $n dispositivo(s)."
        } catch (e: Exception) {
            "ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    override fun stopRaw() {
        rawGen++
    }

    /** Devuelve (y borra) las líneas nuevas de eventos crudos. */
    override fun rawEvents(): String = synchronized(rawLock) {
        val s = rawBuf.toString()
        rawBuf.setLength(0)
        s
    }

    private fun addRaw(line: String) {
        synchronized(rawLock) {
            if (rawBuf.length > 8000) rawBuf.delete(0, 4000)
            rawBuf.append(line).append('\n')
        }
    }

    private fun startReader(label: String, path: String, gen: Int) {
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
                            addRaw("$label KEY ${KEY_NAMES[code] ?: ("0x" + code.toString(16))}=$value")
                        } else if (type == 3) {                // eje
                            val prev = last[code] ?: Int.MIN_VALUE
                            val esCruceta = code == 0x10 || code == 0x11
                            if (esCruceta || prev == Int.MIN_VALUE || Math.abs(value - prev) >= 20) {
                                last[code] = value
                                addRaw("$label ABS ${ABS_NAMES[code] ?: ("0x" + code.toString(16))}=$value")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                addRaw("$label ERROR leyendo $path: ${e.javaClass.simpleName}: ${e.message}")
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
