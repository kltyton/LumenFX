package com.kltyton.lumenfx.gpu.pipeline;

/** Render-thread link session. Only a successfully polled pipeline may enter the device cache. */
public interface LumenMaterialLinks extends AutoCloseable {
    Link submit(LumenRenderPipeline pipeline);

    interface Link extends AutoCloseable {
        /** Return false while the driver is busy. A failed link throws and must remain retryable. */
        boolean poll();
        @Override void close();
    }

    @Override void close();
}
