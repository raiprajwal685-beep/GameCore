package com.gamecore.core.shizuku;

interface IGameCoreShizukuService {
    void destroy() = 16777114;
    int getProcessUid() = 1;
    String runDiagnostic(String commandId) = 2;
    /** mode is one of standard, performance, battery. Returns "ok: ..." or "error: ...". */
    String setGameMode(String mode, String packageName) = 3;
    /** Returns the package's Game Mode to the system default. Returns "ok: ..." or "error: ...". */
    String resetGameMode(String packageName) = 4;
}
