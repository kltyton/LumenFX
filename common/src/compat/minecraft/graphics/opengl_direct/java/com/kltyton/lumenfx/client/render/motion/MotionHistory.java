package com.kltyton.lumenfx.client.render.motion;

import java.util.List;

/** OpenGL-direct counterpart: host motion-vector capture is only available on MC 26.2+. */
public final class MotionHistory {
    public static final MotionHistory INSTANCE = new MotionHistory();

    private MotionHistory() { }

    public boolean isEnabled() { return false; }
    public List<Object> preparedDraws() { return List.of(); }
    public void holdFrame() { }
    public void endFrame() { }
    public void reset() { }
}
