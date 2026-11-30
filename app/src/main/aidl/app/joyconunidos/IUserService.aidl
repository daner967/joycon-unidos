package app.joyconunidos;

// Interfaz con el servicio que corre con permisos de Shizuku (usuario "shell").
interface IUserService {
    // Obligatorio para Shizuku (código reservado).
    void destroy() = 16777114;

    void exit() = 1;
    String diagnose() = 2;
    String createPad() = 3;
    void sendReport(int buttons, int hat, int x, int y, int z, int rz) = 4;
    void destroyPad() = 5;

    // Diagnóstico de los Joy-Con a nivel del sistema (antes de que Android filtre botones).
    String inputInfo() = 6;
    String startRaw() = 7;
    void stopRaw() = 8;
    String rawEvents() = 9;
}
