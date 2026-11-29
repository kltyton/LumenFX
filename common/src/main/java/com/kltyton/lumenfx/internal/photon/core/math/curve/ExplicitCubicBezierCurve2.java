package com.kltyton.lumenfx.internal.photon.core.math.curve;

import com.lowdragmc.photon.utils.PhotonValueSerializable;
import net.minecraft.util.ExtraCodecs;
import com.kltyton.lumenfx.host.valueio.LumenValueInput;
import com.kltyton.lumenfx.host.valueio.LumenValueOutput;
import org.joml.Vector2f;
import org.joml.Vector2fc;

import java.util.Objects;

public class ExplicitCubicBezierCurve2 implements PhotonValueSerializable {
    public Vector2fc p0;
    public Vector2fc c0;
    public Vector2fc c1;
    public Vector2fc p1;

    public ExplicitCubicBezierCurve2(Vector2fc p0, Vector2fc c0, Vector2fc c1, Vector2fc p1) {
        this.p0 = new Vector2f(p0);
        this.c0 = new Vector2f(c0);
        this.c1 = new Vector2f(c1);
        this.p1 = new Vector2f(p1);
    }

    public ExplicitCubicBezierCurve2(LumenValueInput input) {
        deserialize(input);
    }

    public Vector2f getPoint(float t) {
        float u = 1f - t;
        float b0 = u * u * u;
        float b1 = 3f * u * u * t;
        float b2 = 3f * u * t * t;
        float b3 = t * t * t;
        return new Vector2f(
                b0 * p0.x() + b1 * c0.x() + b2 * c1.x() + b3 * p1.x(),
                b0 * p0.y() + b1 * c0.y() + b2 * c1.y() + b3 * p1.y());
    }

    @Override
    public void serialize(LumenValueOutput output) {
        output.store("p0", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC, p0);
        output.store("c0", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC, c0);
        output.store("c1", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC, c1);
        output.store("p1", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC, p1);
    }

    @Override
    public void deserialize(LumenValueInput input) {
        p0 = new Vector2f(input.read("p0", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC).orElseGet(Vector2f::new));
        c0 = new Vector2f(input.read("c0", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC).orElseGet(Vector2f::new));
        c1 = new Vector2f(input.read("c1", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC).orElseGet(Vector2f::new));
        p1 = new Vector2f(input.read("p1", com.kltyton.lumenfx.internal.photon.core.utils.LDLibExtraCodecs.VECTOR2FC).orElseGet(Vector2f::new));
    }

    public ExplicitCubicBezierCurve2 copy() {
        return new ExplicitCubicBezierCurve2(p0, c0, c1, p1);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ExplicitCubicBezierCurve2 that)) return false;
        return Objects.equals(p0, that.p0) && Objects.equals(c0, that.c0)
                && Objects.equals(c1, that.c1) && Objects.equals(p1, that.p1);
    }

    @Override
    public int hashCode() {
        return Objects.hash(p0, c0, c1, p1);
    }
}
