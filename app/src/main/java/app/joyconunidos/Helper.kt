package app.joyconunidos

import kotlin.system.exitProcess

/**
 * El "ayudante": un programa pequeño que Shizuku lanza con permisos de shell.
 * Recibe órdenes por la entrada estándar (una por línea) y responde por la salida estándar.
 */
object Helper {

    private val outLock = Any()

    private fun reply(text: String) {
        synchronized(outLock) {
            System.out.println(text.replace("\n", "\\n"))
            System.out.flush()
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val core = PadCore()
        reply("READY uid=${android.os.Process.myUid()}")
        val input = System.`in`.bufferedReader()
        while (true) {
            val line = input.readLine() ?: break
            val p = line.trim().split(" ")
            try {
                when (p[0]) {
                    "SETUP" -> reply(core.diagnose() + "\n" + core.createPad())
                    "REPORT" -> core.sendReport(
                        p[1].toInt(), p[2].toInt(), p[3].toInt(),
                        p[4].toInt(), p[5].toInt(), p[6].toInt()
                    )
                    "DESTROY" -> {
                        core.destroyPad()
                        reply("Control virtual eliminado.")
                    }
                    "INFO" -> reply(core.inputInfo())
                    "RAW_START" -> reply(core.startRaw { reply("RAW $it") })
                    "RAW_STOP" -> {
                        core.stopRaw()
                        reply("Visor crudo apagado.")
                    }
                    "QUIT" -> break
                }
            } catch (e: Exception) {
                reply("ERROR ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        core.stopRaw()
        core.destroyPad()
        exitProcess(0)
    }
}
