package app.joyconunidos

import java.io.File
import java.io.RandomAccessFile
import kotlin.system.exitProcess

/**
 * Este código corre en un proceso aparte con permisos de "shell" (lo lanza Shizuku).
 * Crea un control virtual escribiendo en /dev/uhid, el dispositivo del sistema
 * que permite inventar un control HID.
 */
class VirtualPadService : IUserService.Stub() {

    private var uhid: RandomAccessFile? = null
    private val lock = Any()
    private val buf = ByteArray(EVENT_SIZE)

    override fun destroy() {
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
