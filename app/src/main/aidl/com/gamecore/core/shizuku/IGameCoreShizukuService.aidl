package com.gamecore.core.shizuku;

interface IGameCoreShizukuService {
    void destroy() = 16777114;
    int getProcessUid() = 1;
    String runDiagnostic(String commandId) = 2;
}
