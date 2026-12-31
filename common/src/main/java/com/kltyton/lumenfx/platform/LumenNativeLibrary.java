package com.kltyton.lumenfx.platform;

import org.lwjgl.system.Library;
import org.lwjgl.system.SharedLibrary;

/** Resolves the bundled platform binary and registers its JNI methods with the JVM. */
public final class LumenNativeLibrary {
    private LumenNativeLibrary() {}

    public static SharedLibrary load(Class<?> owner, String name) {
        SharedLibrary library;
        try {
            library = Library.loadNative(owner, "lumenfx", name, true);
        } catch (StringIndexOutOfBoundsException failure) {
            // LWJGL 3.3.1 assumes an org.lwjgl.* module in its missing-library diagnostic.
            // The module must stay "lumenfx" because it is the resource directory.
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (Library.class.getName().equals(frame.getClassName())
                        && "detectPlatformMismatch".equals(frame.getMethodName())) {
                    UnsatisfiedLinkError error = new UnsatisfiedLinkError("Failed to locate library: "
                            + System.mapLibraryName(name) + " on " + System.getProperty("os.name")
                            + " " + System.getProperty("os.arch"));
                    error.initCause(failure);
                    throw error;
                }
            }
            throw failure;
        }
        String path = library.getPath();
        if (path == null) throw new UnsatisfiedLinkError(name + " has no loadable filesystem path");
        System.load(path);
        return library;
    }
}
