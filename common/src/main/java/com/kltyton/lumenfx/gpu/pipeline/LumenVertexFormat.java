package com.kltyton.lumenfx.gpu.pipeline;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Immutable vertex / instance buffer attribute layout. */
public final class LumenVertexFormat {
    public static final int MAX_VERTEX_ELEMENTS = 32;

    private final int stepRate;
    private final int vertexSize;
    private final List<LumenVertexFormatElement> elements;
    private final Map<String, LumenVertexFormatElement> byName;

    private LumenVertexFormat(int stepRate, int vertexSize, List<LumenVertexFormatElement> elements) {
        this.stepRate = stepRate;
        this.vertexSize = vertexSize;
        this.elements = List.copyOf(elements);
        Map<String, LumenVertexFormatElement> map = new LinkedHashMap<>(elements.size() * 2);
        for (int i = 0; i < elements.size(); i++) {
            LumenVertexFormatElement el = elements.get(i);
            map.put(el.name(), el);
        }
        this.byName = map;
    }

    public static Builder builder(int stepRate) {
        return new Builder(stepRate);
    }

    public static Builder builder() {
        return new Builder(0);
    }

    public int getVertexSize() { return vertexSize; }
    public int getStepRate() { return stepRate; }
    public List<LumenVertexFormatElement> getElements() { return elements; }
    public @Nullable LumenVertexFormatElement getElement(String name) { return byName.get(name); }
    public boolean contains(String name) { return byName.containsKey(name); }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof LumenVertexFormat other)) return false;
        return stepRate == other.stepRate && vertexSize == other.vertexSize && elements.equals(other.elements);
    }

    @Override
    public int hashCode() {
        return Objects.hash(stepRate, vertexSize, elements);
    }

    @Override
    public String toString() {
        return "LumenVertexFormat[stepRate=" + stepRate + ", vertexSize=" + vertexSize + ", elements=" + elements + "]";
    }

    public static final class Builder {
        private final int stepRate;
        private final List<LumenVertexFormatElement> elements = new ArrayList<>();
        private int offset;

        private Builder(int stepRate) {
            this.stepRate = stepRate;
        }

        public Builder addAttribute(String name, LumenGpuFormat format) {
            return addAttribute(name, offset, format.blockSize(), format, 1);
        }

        public Builder addAttribute(String name, int stride, LumenGpuFormat format) {
            return addAttribute(name, offset, stride, format, 1);
        }

        public Builder addAttribute(String name, LumenGpuFormat format, int columns) {
            return addAttribute(name, offset, format.blockSize(), format, columns);
        }

        public Builder addAttribute(String name, int startOffset, int columnStride, LumenGpuFormat format, int columns) {
            if (columns < 0) {
                throw new IllegalArgumentException("Vertex attribute columns must be >= 0: " + columns);
            }
            int curOffset = startOffset;
            for (int c = 0; c < columns; c++) {
                elements.add(new LumenVertexFormatElement(name, curOffset, format));
                curOffset += columnStride;
            }
            offset = Math.max(offset, curOffset);
            return this;
        }

        public LumenVertexFormat build() {
            return new LumenVertexFormat(stepRate, offset, elements);
        }
    }
}
