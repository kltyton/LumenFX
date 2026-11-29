package com.kltyton.lumenfx.gpu;

/** Mutable scissor rectangle state matching Blaze3D ScissorState semantics. */
public final class LumenScissorState {
    private boolean enabled;
    private int x;
    private int y;
    private int width;
    private int height;

    public LumenScissorState() { }

    public LumenScissorState(LumenScissorState other) {
        setFrom(other);
    }

    public void enable(int x, int y, int width, int height) {
        this.enabled = true;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    public void disable() {
        this.enabled = false;
    }

    public boolean enabled() { return enabled; }
    public int x() { return x; }
    public int y() { return y; }
    public int width() { return width; }
    public int height() { return height; }

    public void setFrom(LumenScissorState other) {
        this.enabled = other.enabled;
        this.x = other.x;
        this.y = other.y;
        this.width = other.width;
        this.height = other.height;
    }
}
