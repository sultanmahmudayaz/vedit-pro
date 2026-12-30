package com.sultan.aiaagent.device;

interface IPrivilegedService {
    // Transaction id that Shizuku uses to end the service.
    void destroy() = 16777114;
    // Returns the exit code. Commands outside the fixed list are refused.
    int run(in String[] command) = 1;
}
