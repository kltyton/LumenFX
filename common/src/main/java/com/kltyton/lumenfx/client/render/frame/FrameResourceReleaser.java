package com.kltyton.lumenfx.client.render.frame;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Defers destruction of transient GPU views and targets until the end of the active render frame.
 */
public final class FrameResourceReleaser {
    private static final Logger LOGGER = LoggerFactory.getLogger(FrameResourceReleaser.class);
    private static final List<AutoCloseable> PENDING = new ArrayList<>();

    private FrameResourceReleaser() { }

    public static synchronized void closeAtFrameEnd(@Nullable AutoCloseable resource) {
        if (resource != null) {
            PENDING.add(resource);
        }
    }

    public static void endFrame() {
        List<AutoCloseable> batch;
        synchronized (FrameResourceReleaser.class) {
            if (PENDING.isEmpty()) return;
            batch = new ArrayList<>(PENDING);
            PENDING.clear();
        }
        for (AutoCloseable resource : batch) {
            try {
                resource.close();
            } catch (Exception e) {
                LOGGER.warn("Failed releasing end-of-frame GPU resource", e);
            }
        }
    }
}
