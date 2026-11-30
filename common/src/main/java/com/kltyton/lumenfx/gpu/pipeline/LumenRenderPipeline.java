package com.kltyton.lumenfx.gpu.pipeline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Immutable graphics pipeline state description shared across Blaze3D/RenderPearl and Direct OpenGL. */
public final class LumenRenderPipeline {
    private static final AtomicInteger NEXT_SORT_KEY = new AtomicInteger(1);

    public static final Snippet GLOBALS_SNIPPET = builder()
            .withBindGroupLayout(LumenBindGroupLayout.GLOBALS)
            .buildSnippet();
    public static final Snippet MATRICES_PROJECTION_SNIPPET = builder()
            .withBindGroupLayout(LumenBindGroupLayout.MATRICES_PROJECTION)
            .buildSnippet();
    public static final Snippet MATRICES_FOG_SNIPPET = builder()
            .withBindGroupLayout(LumenBindGroupLayout.MATRICES_PROJECTION)
            .withBindGroupLayout(LumenBindGroupLayout.FOG)
            .buildSnippet();

    private final Identifier location;
    private final Identifier vertexShader;
    private final Identifier fragmentShader;
    private final LumenShaderDefines shaderDefines;
    private final List<LumenBindGroupLayout> bindGroupLayouts;
    private final LumenColorTargetState[] colorTargetStates;
    private final @Nullable LumenDepthStencilState depthStencilState;
    private final LumenPolygonMode polygonMode;
    private final boolean cull;
    private final LumenVertexFormat[] vertexFormatBindings;
    private final LumenPrimitiveTopology primitiveTopology;
    private final int sortKey;

    private LumenRenderPipeline(Identifier location, Identifier vertexShader, Identifier fragmentShader,
                                LumenShaderDefines shaderDefines, List<LumenBindGroupLayout> bindGroupLayouts,
                                LumenColorTargetState[] colorTargetStates, @Nullable LumenDepthStencilState depthStencilState,
                                LumenPolygonMode polygonMode, boolean cull,
                                LumenVertexFormat[] vertexFormatBindings, LumenPrimitiveTopology primitiveTopology) {
        this.location = location;
        this.vertexShader = vertexShader;
        this.fragmentShader = fragmentShader;
        this.shaderDefines = shaderDefines;
        this.bindGroupLayouts = List.copyOf(bindGroupLayouts);
        this.colorTargetStates = colorTargetStates.clone();
        this.depthStencilState = depthStencilState;
        this.polygonMode = polygonMode;
        this.cull = cull;
        this.vertexFormatBindings = vertexFormatBindings.clone();
        this.primitiveTopology = primitiveTopology;
        this.sortKey = NEXT_SORT_KEY.getAndIncrement();
    }

    public static Builder builder(Snippet... snippets) {
        Builder builder = new Builder();
        for (Snippet snippet : snippets) {
            builder.applySnippet(snippet);
        }
        return builder;
    }

    public int getSortKey() { return sortKey; }
    public Identifier getLocation() { return location; }
    public Identifier getVertexShader() { return vertexShader; }
    public Identifier getFragmentShader() { return fragmentShader; }
    public LumenShaderDefines getShaderDefines() { return shaderDefines; }
    public List<LumenBindGroupLayout> getBindGroupLayouts() { return bindGroupLayouts; }
    public LumenColorTargetState[] getColorTargetStates() { return colorTargetStates.clone(); }
    public LumenColorTargetState getColorTargetState() {
        return colorTargetStates.length > 0 && colorTargetStates[0] != null
                ? colorTargetStates[0] : LumenColorTargetState.DEFAULT;
    }
    public @Nullable LumenDepthStencilState getDepthStencilState() { return depthStencilState; }
    public LumenPolygonMode getPolygonMode() { return polygonMode; }
    public boolean isCull() { return cull; }
    public LumenVertexFormat[] getVertexFormatBindings() { return vertexFormatBindings.clone(); }
    public @Nullable LumenVertexFormat getVertexFormatBinding(int index) {
        return index >= 0 && index < vertexFormatBindings.length ? vertexFormatBindings[index] : null;
    }
    public LumenPrimitiveTopology getPrimitiveTopology() { return primitiveTopology; }
    public boolean wantsDepthTexture() { return depthStencilState != null; }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.location = this.location;
        b.vertexShader = this.vertexShader;
        b.fragmentShader = this.fragmentShader;
        b.defines.addAll(this.shaderDefines);
        b.bindGroupLayouts.addAll(this.bindGroupLayouts);
        for (int i = 0; i < this.colorTargetStates.length && i < b.colorTargets.length; i++) {
            b.colorTargets[i] = this.colorTargetStates[i];
        }
        b.activeColorTargets = this.colorTargetStates.length;
        b.hasDepthStencilOverride = true;
        b.depthStencilState = this.depthStencilState;
        b.polygonMode = this.polygonMode;
        b.cull = this.cull;
        b.vertexBindings = this.vertexFormatBindings.clone();
        b.primitiveTopology = this.primitiveTopology;
        return b;
    }

    @Override
    public String toString() {
        return "LumenRenderPipeline[" + location + "]";
    }

    public record Snippet(Optional<Identifier> vertexShader, Optional<Identifier> fragmentShader,
                          Optional<LumenShaderDefines> shaderDefines, Optional<List<LumenBindGroupLayout>> bindGroupLayouts,
                          LumenColorTargetState[] colorTargetStates, int activeColorTargetStateCount,
                          Optional<LumenDepthStencilState> depthStencilState, Optional<LumenPolygonMode> polygonMode,
                          Optional<Boolean> cull, LumenVertexFormat[] vertexFormatPerBuffer,
                          Optional<LumenPrimitiveTopology> vertexFormatMode) {
        public Snippet {
            colorTargetStates = colorTargetStates == null ? new LumenColorTargetState[0] : colorTargetStates.clone();
            vertexFormatPerBuffer = vertexFormatPerBuffer == null ? new LumenVertexFormat[0] : vertexFormatPerBuffer.clone();
        }
    }

    public static Identifier derivedLocation(@Nullable LumenRenderPipeline host, String path) {
        if (host != null && host.getLocation().getNamespace().contains("sodium")) {
            return Identifier.fromNamespaceAndPath("lumenfx_sodium", path);
        }
        return Identifier.fromNamespaceAndPath("lumenfx", path);
    }

    public static final class Builder {
        private @Nullable Identifier location;
        private @Nullable Identifier vertexShader;
        private @Nullable Identifier fragmentShader;
        private final LumenShaderDefines.Builder defines = LumenShaderDefines.builder();
        private final List<LumenBindGroupLayout> bindGroupLayouts = new ArrayList<>();
        private final LumenColorTargetState[] colorTargets = new LumenColorTargetState[LumenColorTargetState.MAX_COLOR_TARGETS];
        private int activeColorTargets;
        private boolean hasDepthStencilOverride;
        private @Nullable LumenDepthStencilState depthStencilState;
        private LumenPolygonMode polygonMode = LumenPolygonMode.FILL;
        private boolean hasPolygonModeOverride;
        private boolean cull = true;
        private boolean hasCullOverride;
        private LumenVertexFormat[] vertexBindings = new LumenVertexFormat[0];
        private LumenPrimitiveTopology primitiveTopology = LumenPrimitiveTopology.TRIANGLES;
        private boolean hasPrimitiveTopologyOverride;

        private void applySnippet(Snippet snippet) {
            snippet.vertexShader().ifPresent(v -> this.vertexShader = v);
            snippet.fragmentShader().ifPresent(f -> this.fragmentShader = f);
            snippet.shaderDefines().ifPresent(this.defines::addAll);
            snippet.bindGroupLayouts().ifPresent(this.bindGroupLayouts::addAll);
            if (snippet.activeColorTargetStateCount() > 0) {
                for (int i = 0; i < snippet.activeColorTargetStateCount() && i < colorTargets.length; i++) {
                    if (i < snippet.colorTargetStates().length) {
                        colorTargets[i] = snippet.colorTargetStates()[i];
                    }
                }
                activeColorTargets = Math.max(activeColorTargets, snippet.activeColorTargetStateCount());
            }
            if (snippet.depthStencilState().isPresent()) {
                hasDepthStencilOverride = true;
                depthStencilState = snippet.depthStencilState().get();
            }
            snippet.polygonMode().ifPresent(p -> this.polygonMode = p);
            snippet.cull().ifPresent(c -> this.cull = c);
            if (snippet.vertexFormatPerBuffer().length > 0) {
                for (int i = 0; i < snippet.vertexFormatPerBuffer().length; i++) {
                    if (snippet.vertexFormatPerBuffer()[i] != null) {
                        withVertexBinding(i, snippet.vertexFormatPerBuffer()[i]);
                    }
                }
            }
            snippet.vertexFormatMode().ifPresent(t -> this.primitiveTopology = t);
        }

        public Builder withLocation(String id) {
            this.location = Identifier.parse(id);
            return this;
        }

        public Builder withLocation(Identifier id) {
            this.location = Objects.requireNonNull(id, "location");
            return this;
        }

        public Builder withVertexShader(String id) {
            this.vertexShader = Identifier.parse(id);
            return this;
        }

        public Builder withVertexShader(Identifier id) {
            this.vertexShader = Objects.requireNonNull(id, "vertexShader");
            return this;
        }

        public Builder withFragmentShader(String id) {
            this.fragmentShader = Identifier.parse(id);
            return this;
        }

        public Builder withFragmentShader(Identifier id) {
            this.fragmentShader = Objects.requireNonNull(id, "fragmentShader");
            return this;
        }

        public Builder withShaderDefine(String flag) {
            defines.define(flag);
            return this;
        }

        public Builder withShaderDefine(String key, int value) {
            defines.define(key, value);
            return this;
        }

        public Builder withShaderDefine(String key, float value) {
            defines.define(key, value);
            return this;
        }

        public Builder withShaderDefine(String key, String value) {
            defines.define(key, value);
            return this;
        }

        public Builder withBindGroupLayout(LumenBindGroupLayout layout) {
            bindGroupLayouts.add(Objects.requireNonNull(layout, "layout"));
            return this;
        }

        public Builder withPolygonMode(LumenPolygonMode mode) {
            this.hasPolygonModeOverride = true;
            this.polygonMode = Objects.requireNonNull(mode, "polygonMode");
            return this;
        }

        public Builder withCull(boolean cull) {
            this.hasCullOverride = true;
            this.cull = cull;
            return this;
        }

        public Builder withColorTargetState(int index, LumenColorTargetState state) {
            colorTargets[index] = Objects.requireNonNull(state, "state");
            activeColorTargets = Math.max(activeColorTargets, index + 1);
            return this;
        }

        public Builder withUnusedColorTargetState(int index) {
            colorTargets[index] = null;
            activeColorTargets = Math.max(activeColorTargets, index + 1);
            return this;
        }

        public Builder withColorTargetState(LumenColorTargetState state) {
            return withColorTargetState(0, state);
        }

        public Builder withDepthStencilState(@Nullable LumenDepthStencilState state) {
            this.hasDepthStencilOverride = true;
            this.depthStencilState = state;
            return this;
        }

        public Builder withDepthStencilState(Optional<LumenDepthStencilState> state) {
            this.hasDepthStencilOverride = true;
            this.depthStencilState = state.orElse(null);
            return this;
        }

        public Builder withVertexBinding(int slot, LumenVertexFormat format) {
            if (slot >= vertexBindings.length) {
                vertexBindings = Arrays.copyOf(vertexBindings, slot + 1);
            }
            vertexBindings[slot] = Objects.requireNonNull(format, "format");
            return this;
        }

        public Builder withPrimitiveTopology(LumenPrimitiveTopology topology) {
            this.hasPrimitiveTopologyOverride = true;
            this.primitiveTopology = Objects.requireNonNull(topology, "topology");
            return this;
        }

        public Snippet buildSnippet() {
            LumenShaderDefines builtDefines = defines.build();
            LumenColorTargetState[] targetSlice = activeColorTargets == 0
                    ? new LumenColorTargetState[0]
                    : Arrays.copyOf(colorTargets, activeColorTargets);
            return new Snippet(
                    Optional.ofNullable(vertexShader),
                    Optional.ofNullable(fragmentShader),
                    builtDefines.isEmpty() ? Optional.empty() : Optional.of(builtDefines),
                    bindGroupLayouts.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(bindGroupLayouts)),
                    targetSlice,
                    activeColorTargets,
                    hasDepthStencilOverride ? Optional.ofNullable(depthStencilState) : Optional.empty(),
                    hasPolygonModeOverride ? Optional.of(polygonMode) : Optional.empty(),
                    hasCullOverride ? Optional.of(cull) : Optional.empty(),
                    vertexBindings,
                    hasPrimitiveTopologyOverride ? Optional.of(primitiveTopology) : Optional.empty()
            );
        }

        public LumenRenderPipeline build() {
            if (location == null) throw new IllegalStateException("Pipeline location is required");
            if (vertexShader == null) throw new IllegalStateException("Vertex shader is required for " + location);
            if (fragmentShader == null) throw new IllegalStateException("Fragment shader is required for " + location);
            LumenColorTargetState[] targets = activeColorTargets == 0
                    ? new LumenColorTargetState[] { LumenColorTargetState.DEFAULT }
                    : Arrays.copyOf(colorTargets, activeColorTargets);
            return new LumenRenderPipeline(
                    location, vertexShader, fragmentShader, defines.build(), bindGroupLayouts,
                    targets, depthStencilState, polygonMode, cull, vertexBindings, primitiveTopology
            );
        }
    }
}
