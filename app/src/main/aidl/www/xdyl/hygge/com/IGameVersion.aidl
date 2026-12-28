package www.xdyl.hygge.com;

import android.os.ParcelFileDescriptor;

// Pinned to a single verified game folder. No shell commands or arbitrary file API.
interface IGameVersion {
    void verifyAccess();
    boolean checkNeoForge();
    String[] beginUpdate();
    boolean matches(String name, long size, String sha256);
    void stage(String name, long size, String sha256, in ParcelFileDescriptor source);
    void commit(in String[] replacements, in String[] removals);
    void closeUpdate();
    boolean hasPack();
    void installPack(in ParcelFileDescriptor source);
}
