package www.xdyl.hygge.com;

import www.xdyl.hygge.com.IGameVersion;

// All paths are relative to the calling user's primary Android/data directory.
interface IGameStorage {
    String[] directories(String relative) = 0;
    IGameVersion openVersion(String launcher, String version) = 1;
    // Shizuku's reserved USER_SERVICE_TRANSACTION_destroy (FIRST_CALL_TRANSACTION + id).
    void destroy() = 16777114;
}
