package com.kltyton.lumenfx.client.graphics;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ARBDrawBuffersBlend;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Per-attachment OpenGL blend state tracker and dispatcher for Minecraft 26.2.
 *
 * <p>Resolves an upstream MC 26.2 {@code GlStateManager}/{@code GlCommandEncoder} MRT bug
 * (later fixed by Mojang in MC 26.3 RenderPearl):
 * <ol>
 *   <li>{@code GlStateManager._enableBlend(int)} and {@code _disableBlend(int)} cached a separate
 *       {@code BooleanState} per attachment {@code 0..7}, yet {@code BooleanState.setEnabled} emitted
 *       global {@code glEnable(GL_BLEND)} / {@code glDisable(GL_BLEND)} instead of indexed
 *       {@code glEnablei(GL_BLEND, i)} / {@code glDisablei(GL_BLEND, i)}. Disabling blend on an
 *       auxiliary attachment (such as attachment 2 transitioning from translucent to ignored during
 *       {@code SceneSurfaceCapture}) silently disabled attachment 0 in OpenGL while leaving
 *       {@code BLEND[0]} cached as enabled.</li>
 *   <li>{@code GlCommandEncoder.applyPipelineState} looped over all color targets calling global
 *       {@code _blendFuncSeparate} / {@code _blendEquationSeparate}, which could overwrite attachment 0
 *       when an auxiliary attachment used distinct factors or equations.</li>
 * </ol>
 */
public final class GlIndexedBlendState {
    public static final int MAX_DRAW_BUFFERS = 8;
    public static final int GL_ONE = 1;
    public static final int GL_ZERO = 0;
    public static final int GL_FUNC_ADD = 0x8006;

    /** Abstraction over OpenGL blend calls so state transitions can be verified deterministically in unit tests. */
    public interface Ops {
        void enableBlendGlobal();

        void disableBlendGlobal();

        void enableBlendIndexed(int index);

        void disableBlendIndexed(int index);

        boolean supportsIndexedBlendFunc();

        void blendFuncSeparateGlobal(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha);

        void blendFuncSeparateIndexed(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha);

        void blendEquationSeparateGlobal(int modeRgb, int modeAlpha);

        void blendEquationSeparateIndexed(int index, int modeRgb, int modeAlpha);
    }

    private static final Ops LIVE_GL_OPS = new Ops() {
        @Override
        public void enableBlendGlobal() {
            GL33C.glEnable(GL33C.GL_BLEND);
        }

        @Override
        public void disableBlendGlobal() {
            GL33C.glDisable(GL33C.GL_BLEND);
        }

        @Override
        public void enableBlendIndexed(int index) {
            GL33C.glEnablei(GL33C.GL_BLEND, index);
        }

        @Override
        public void disableBlendIndexed(int index) {
            GL33C.glDisablei(GL33C.GL_BLEND, index);
        }

        @Override
        public boolean supportsIndexedBlendFunc() {
            GLCapabilities caps = GL.getCapabilities();
            return caps.OpenGL40 || caps.GL_ARB_draw_buffers_blend;
        }

        @Override
        public void blendFuncSeparateGlobal(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
            GL33C.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }

        @Override
        public void blendFuncSeparateIndexed(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
            GLCapabilities caps = GL.getCapabilities();
            if (caps.OpenGL40) {
                GL40C.glBlendFuncSeparatei(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
            } else if (caps.GL_ARB_draw_buffers_blend) {
                ARBDrawBuffersBlend.glBlendFuncSeparateiARB(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
            } else {
                GL33C.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            }
        }

        @Override
        public void blendEquationSeparateGlobal(int modeRgb, int modeAlpha) {
            GL33C.glBlendEquationSeparate(modeRgb, modeAlpha);
        }

        @Override
        public void blendEquationSeparateIndexed(int index, int modeRgb, int modeAlpha) {
            GLCapabilities caps = GL.getCapabilities();
            if (caps.OpenGL40) {
                GL40C.glBlendEquationSeparatei(index, modeRgb, modeAlpha);
            } else if (caps.GL_ARB_draw_buffers_blend) {
                ARBDrawBuffersBlend.glBlendEquationSeparateiARB(index, modeRgb, modeAlpha);
            } else {
                GL33C.glBlendEquationSeparate(modeRgb, modeAlpha);
            }
        }
    };

    public static final GlIndexedBlendState INSTANCE = new GlIndexedBlendState(LIVE_GL_OPS);

    private static final class ThreadScope {
        boolean multiTargetApply;
        int activeEnableIndex = -1;
        boolean enableIntercepted;
        int activeFuncIndex = -1;
        int activeEquationIndex = -1;
    }

    private final Ops ops;
    private final @Nullable GlBooleanStateAccess[] booleanStates = new GlBooleanStateAccess[MAX_DRAW_BUFFERS];
    private int registeredStateCount;
    private final boolean[] enabled = new boolean[MAX_DRAW_BUFFERS];
    private final int[] srcRgb = new int[MAX_DRAW_BUFFERS];
    private final int[] dstRgb = new int[MAX_DRAW_BUFFERS];
    private final int[] srcAlpha = new int[MAX_DRAW_BUFFERS];
    private final int[] dstAlpha = new int[MAX_DRAW_BUFFERS];
    private final int[] modeRgb = new int[MAX_DRAW_BUFFERS];
    private final int[] modeAlpha = new int[MAX_DRAW_BUFFERS];
    private final ThreadLocal<ThreadScope> scope = ThreadLocal.withInitial(ThreadScope::new);

    public GlIndexedBlendState(Ops ops) {
        this.ops = ops;
        Arrays.fill(this.srcRgb, GL_ONE);
        Arrays.fill(this.dstRgb, GL_ZERO);
        Arrays.fill(this.srcAlpha, GL_ONE);
        Arrays.fill(this.dstAlpha, GL_ZERO);
        Arrays.fill(this.modeRgb, GL_FUNC_ADD);
        Arrays.fill(this.modeAlpha, GL_FUNC_ADD);
    }

    public void registerBlendBooleanState(GlBooleanStateAccess state) {
        if (this.registeredStateCount < MAX_DRAW_BUFFERS) {
            this.booleanStates[this.registeredStateCount++] = state;
        }
    }

    public boolean enterMultiTargetApply() {
        ThreadScope s = this.scope.get();
        boolean prev = s.multiTargetApply;
        s.multiTargetApply = true;
        return prev;
    }

    public void exitMultiTargetApply(boolean previous) {
        this.scope.get().multiTargetApply = previous;
    }

    public boolean isMultiTargetApply() {
        return this.scope.get().multiTargetApply;
    }

    public int enterIndexedFunc(int index) {
        ThreadScope s = this.scope.get();
        int prev = s.activeFuncIndex;
        s.activeFuncIndex = index;
        return prev;
    }

    public void exitIndexedFunc(int previous) {
        this.scope.get().activeFuncIndex = previous;
    }

    public int enterIndexedEquation(int index) {
        ThreadScope s = this.scope.get();
        int prev = s.activeEquationIndex;
        s.activeEquationIndex = index;
        return prev;
    }

    public void exitIndexedEquation(int previous) {
        this.scope.get().activeEquationIndex = previous;
    }

    /**
     * Wraps {@code BLEND[index].mode.enable()} / {@code disable()} inside {@code GlStateManager._enableBlend(int)}
     * and {@code _disableBlend(int)}, preserving upstream {@code BooleanState.enabled} semantics and Iris locks.
     */
    public void runBlendToggle(int index, boolean targetEnabled, GlBooleanStateAccess state, Runnable invokeOriginal) {
        if (index >= 0 && index < MAX_DRAW_BUFFERS && this.booleanStates[index] == null) {
            this.booleanStates[index] = state;
        }
        ThreadScope s = this.scope.get();
        boolean useIndexed = index > 0 || s.multiTargetApply;
        boolean wasEnabled = state.lumenfx$isEnabled();
        int prevEnableIndex = s.activeEnableIndex;
        boolean prevIntercepted = s.enableIntercepted;
        s.activeEnableIndex = useIndexed ? index : -1;
        s.enableIntercepted = false;
        try {
            invokeOriginal.run();
            boolean intercepted = s.enableIntercepted;
            if (useIndexed) {
                if (intercepted) {
                    if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                        this.enabled[index] = targetEnabled;
                    }
                } else if (index == 0 && state.lumenfx$isEnabled() == targetEnabled && wasEnabled != targetEnabled) {
                    // External mixin (e.g., Iris MixinBooleanState on stateUnknown) intercepted setEnabled and
                    // emitted a global glEnable/glDisable(GL_BLEND); keep all 8 slots aligned with GL.
                    syncAllSlotsWithoutGl(targetEnabled);
                } else if (index >= 0 && index < MAX_DRAW_BUFFERS && this.enabled[index] != targetEnabled) {
                    emitIndexedEnable(index, targetEnabled);
                    this.enabled[index] = targetEnabled;
                    state.lumenfx$syncEnabledWithoutGl(targetEnabled);
                }
            } else {
                // Single-target global toggle (index == 0 outside MRT, including Iris overrideBlend/restoreBlend).
                if (intercepted) {
                    syncAllSlotsWithoutGl(targetEnabled);
                } else if (wasEnabled != state.lumenfx$isEnabled()) {
                    // External mixin (e.g., Iris stateUnknown) already emitted global glEnable/glDisable.
                    syncAllSlotsWithoutGl(targetEnabled);
                } else if (anyEnableSlotDiffersFrom(targetEnabled)) {
                    // Slot 0 already matched targetEnabled, so vanilla skipped GL, yet another draw buffer differed.
                    // Emit global GL toggle and synchronize all 8 slots.
                    if (targetEnabled) {
                        this.ops.enableBlendGlobal();
                    } else {
                        this.ops.disableBlendGlobal();
                    }
                    syncAllSlotsWithoutGl(targetEnabled);
                }
            }
        } finally {
            s.activeEnableIndex = prevEnableIndex;
            s.enableIntercepted = prevIntercepted;
        }
    }

    /**
     * Called from {@code GlBooleanStateMixin} wrapping {@code GL33C.glEnable(GL_BLEND)} / {@code glDisable(GL_BLEND)}.
     */
    public void onBooleanStateGlToggle(boolean enable) {
        ThreadScope s = this.scope.get();
        s.enableIntercepted = true;
        int index = s.activeEnableIndex;
        if (index >= 0) {
            emitIndexedEnable(index, enable);
            if (index < MAX_DRAW_BUFFERS) {
                this.enabled[index] = enable;
            }
        } else {
            if (enable) {
                this.ops.enableBlendGlobal();
            } else {
                this.ops.disableBlendGlobal();
            }
            syncAllSlotsWithoutGl(enable);
        }
    }

    /**
     * Called from {@code GlStateManagerBlendMixin} wrapping {@code GL33C.glBlendFuncSeparate} inside
     * {@code GlStateManager.glBlendFuncSeparate}.
     */
    public void onGlBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        int index = this.scope.get().activeFuncIndex;
        if (index >= 0 && this.ops.supportsIndexedBlendFunc()) {
            this.ops.blendFuncSeparateIndexed(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (index < MAX_DRAW_BUFFERS) {
                this.srcRgb[index] = srcRgb;
                this.dstRgb[index] = dstRgb;
                this.srcAlpha[index] = srcAlpha;
                this.dstAlpha[index] = dstAlpha;
            }
        } else {
            this.ops.blendFuncSeparateGlobal(srcRgb, dstRgb, srcAlpha, dstAlpha);
            recordGlobalBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    /**
     * Called at the tail of {@code GlStateManager._blendFuncSeparate(IIII)} when vanilla's slot-0 check
     * skipped the GL call, to guarantee coherence if a non-zero attachment held different factors.
     */
    public void ensureBlendFuncCoherent(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        int index = this.scope.get().activeFuncIndex;
        if (index >= 0) {
            if (index < MAX_DRAW_BUFFERS && funcDiffersAt(index, srcRgb, dstRgb, srcAlpha, dstAlpha)) {
                blendFuncSeparateIndexed(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
            }
        } else if (anyFuncSlotDiffersFrom(srcRgb, dstRgb, srcAlpha, dstAlpha)) {
            this.ops.blendFuncSeparateGlobal(srcRgb, dstRgb, srcAlpha, dstAlpha);
            recordGlobalBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    /**
     * Directly applies per-attachment blend factors for auxiliary attachments ({@code index > 0}) inside
     * {@code GlCommandEncoder.applyPipelineState} without clobbering attachment 0 or {@code BLEND[0]}.
     */
    public void blendFuncSeparateIndexed(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (this.ops.supportsIndexedBlendFunc()) {
            if (index < 0 || index >= MAX_DRAW_BUFFERS || funcDiffersAt(index, srcRgb, dstRgb, srcAlpha, dstAlpha)) {
                this.ops.blendFuncSeparateIndexed(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    this.srcRgb[index] = srcRgb;
                    this.dstRgb[index] = dstRgb;
                    this.srcAlpha[index] = srcAlpha;
                    this.dstAlpha[index] = dstAlpha;
                }
            }
        } else if (!this.enabled[0] && anyFuncSlotDiffersFrom(srcRgb, dstRgb, srcAlpha, dstAlpha)) {
            // Pure GL 3.3 fallback without ARB_draw_buffers_blend: only update global func if attachment 0 is unblended.
            this.ops.blendFuncSeparateGlobal(srcRgb, dstRgb, srcAlpha, dstAlpha);
            recordGlobalBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    /**
     * Called from {@code GlStateManagerBlendMixin} wrapping {@code GL33C.glBlendEquationSeparate} inside
     * {@code GlStateManager.glBlendEquationSeparate}.
     */
    public void onGlBlendEquationSeparate(int modeRgb, int modeAlpha) {
        int index = this.scope.get().activeEquationIndex;
        if (index >= 0 && this.ops.supportsIndexedBlendFunc()) {
            this.ops.blendEquationSeparateIndexed(index, modeRgb, modeAlpha);
            if (index < MAX_DRAW_BUFFERS) {
                this.modeRgb[index] = modeRgb;
                this.modeAlpha[index] = modeAlpha;
            }
        } else {
            this.ops.blendEquationSeparateGlobal(modeRgb, modeAlpha);
            recordGlobalBlendEquation(modeRgb, modeAlpha);
        }
    }

    public void ensureBlendEquationCoherent(int modeRgb, int modeAlpha) {
        int index = this.scope.get().activeEquationIndex;
        if (index >= 0) {
            if (index < MAX_DRAW_BUFFERS && equationDiffersAt(index, modeRgb, modeAlpha)) {
                blendEquationSeparateIndexed(index, modeRgb, modeAlpha);
            }
        } else if (anyEquationSlotDiffersFrom(modeRgb, modeAlpha)) {
            this.ops.blendEquationSeparateGlobal(modeRgb, modeAlpha);
            recordGlobalBlendEquation(modeRgb, modeAlpha);
        }
    }

    public void blendEquationSeparateIndexed(int index, int modeRgb, int modeAlpha) {
        if (this.ops.supportsIndexedBlendFunc()) {
            if (index < 0 || index >= MAX_DRAW_BUFFERS || equationDiffersAt(index, modeRgb, modeAlpha)) {
                this.ops.blendEquationSeparateIndexed(index, modeRgb, modeAlpha);
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    this.modeRgb[index] = modeRgb;
                    this.modeAlpha[index] = modeAlpha;
                }
            }
        } else if (!this.enabled[0] && anyEquationSlotDiffersFrom(modeRgb, modeAlpha)) {
            this.ops.blendEquationSeparateGlobal(modeRgb, modeAlpha);
            recordGlobalBlendEquation(modeRgb, modeAlpha);
        }
    }

    private void emitIndexedEnable(int index, boolean enable) {
        if (enable) {
            this.ops.enableBlendIndexed(index);
        } else {
            this.ops.disableBlendIndexed(index);
        }
    }

    private void syncAllSlotsWithoutGl(boolean value) {
        Arrays.fill(this.enabled, value);
        for (int i = 0; i < MAX_DRAW_BUFFERS; i++) {
            GlBooleanStateAccess access = this.booleanStates[i];
            if (access != null) {
                access.lumenfx$syncEnabledWithoutGl(value);
            }
        }
    }

    private boolean anyEnableSlotDiffersFrom(boolean value) {
        for (int i = 0; i < MAX_DRAW_BUFFERS; i++) {
            if (this.enabled[i] != value) {
                return true;
            }
        }
        return false;
    }

    private boolean funcDiffersAt(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        return this.srcRgb[index] != srcRgb
                || this.dstRgb[index] != dstRgb
                || this.srcAlpha[index] != srcAlpha
                || this.dstAlpha[index] != dstAlpha;
    }

    private boolean anyFuncSlotDiffersFrom(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        for (int i = 0; i < MAX_DRAW_BUFFERS; i++) {
            if (funcDiffersAt(i, srcRgb, dstRgb, srcAlpha, dstAlpha)) {
                return true;
            }
        }
        return false;
    }

    private void recordGlobalBlendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        Arrays.fill(this.srcRgb, srcRgb);
        Arrays.fill(this.dstRgb, dstRgb);
        Arrays.fill(this.srcAlpha, srcAlpha);
        Arrays.fill(this.dstAlpha, dstAlpha);
    }

    private boolean equationDiffersAt(int index, int modeRgb, int modeAlpha) {
        return this.modeRgb[index] != modeRgb || this.modeAlpha[index] != modeAlpha;
    }

    private boolean anyEquationSlotDiffersFrom(int modeRgb, int modeAlpha) {
        for (int i = 0; i < MAX_DRAW_BUFFERS; i++) {
            if (equationDiffersAt(i, modeRgb, modeAlpha)) {
                return true;
            }
        }
        return false;
    }

    private void recordGlobalBlendEquation(int modeRgb, int modeAlpha) {
        Arrays.fill(this.modeRgb, modeRgb);
        Arrays.fill(this.modeAlpha, modeAlpha);
    }
}
