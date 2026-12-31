package com.kltyton.lumenfx.client;

import java.util.function.Consumer;

/** Tracks the texture snapshot separately from the earlier transfer of native programs. */
final class ReloadOwnership {
    private boolean installed;

    boolean installed() {
        return installed;
    }

    /** The live snapshot has already changed. On failure no caller can receive the retired one. */
    <T> T afterSwap(T retired, Runnable callbacks, Consumer<T> release) {
        if (installed) throw new IllegalStateException("Resource snapshot already installed");
        installed = true;
        try {
            callbacks.run();
            return retired;
        } catch (RuntimeException | Error failure) {
            try { release.accept(retired); }
            catch (RuntimeException | Error other) {
                if (failure != other) failure.addSuppressed(other);
            }
            throw failure;
        }
    }
}
