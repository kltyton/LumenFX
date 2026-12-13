package com.kltyton.lumenfx.client.simulation.niagara;

import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import java.util.List;

/** Backend-specific runtime classes prewarmed on DirectGL targets. */
final class BackendPrewarmClasses {
    static final List<Class<?>> CLASSES = List.of(
            DirectGlHostRuntime.class,
            DirectGlLumenGpuBackend.class
    );

    private BackendPrewarmClasses() { }
}
