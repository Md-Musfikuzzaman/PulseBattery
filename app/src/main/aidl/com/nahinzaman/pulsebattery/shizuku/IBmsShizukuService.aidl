package com.nahinzaman.pulsebattery.shizuku;

interface IBmsShizukuService {
    void destroy() = 16777114;
    int getUid() = 1;
    String execCommand(String command, long timeoutMs) = 2;
    String queryAllBatterySources(String targetPackage) = 3;
    String dumpService(String serviceName, in String[] args) = 4;
}
