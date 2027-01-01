package com.kltyton.lumenfx.client.surface.capture;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface.Vertex;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** The bound tree retains only selected geometry plus its live transform ancestors. */
public final class PosedModelTopology {
    // Include hidden variants at bind time. The builder separately limits the active pose.
    private static final int MAX_BOUND_TRIANGLES = 32_768;
    private static final int MAX_BOUND_PARTS = 4_096;
    private final Part root;
    private final Set<String> paths;

    public PosedModelTopology(ModelPart model, Predicate<String> filter) {
        root = new Part(model);
        Map<String, Part> selected = new LinkedHashMap<>();
        CubeFaces faces = new CubeFaces();
        BindBudget budget = new BindBudget();
        // The public visitor emits even hidden parts. Bake local geometry once, never its
        // possibly hidden, singular or entity-specific bind-time pose.
        model.visit(new PoseStack(), (ignored, path, index, cube) -> {
            if (index == 0 && filter.test(path)) {
                selected.put(path, root.descendant(path, budget));
            }
            Part part = selected.get(path);
            if (part != null) faces.read(cube, face -> {
                budget.triangles += face.length / 5 - 2;
                if (budget.triangles > MAX_BOUND_TRIANGLES) {
                    throw new IllegalArgumentException("ModelPart capture exceeds bound triangle budget at " + path);
                }
                part.faces.add(face);
            });
        });
        paths = Collections.unmodifiableSet(selected.keySet());
    }

    public Set<String> paths() {
        return paths;
    }

    public int appendTo(ParticleSurface.Builder out, Matrix4fc modelToEmitter, int argb) {
        if ((argb >>> 24) == 0 || paths.isEmpty() || !root.model.visible) return 0;
        if (!modelToEmitter.isFinite() || !modelToEmitter.isAffine()) {
            throw new IllegalArgumentException("Expected a finite affine model-to-emitter matrix");
        }
        int before = out.triangleCount();
        PoseStack stack = new PoseStack();
        stack.last().pose().set(modelToEmitter);
        root.emit(stack, new Frame(out, argb));
        return out.triangleCount() - before;
    }

    private static final class BindBudget {
        int parts = 1;
        int triangles;
    }

    private static final class Part {
        final ModelPart model;
        final Map<String, Part> children = new LinkedHashMap<>();
        final List<float[]> faces = new ArrayList<>();

        Part(ModelPart model) {
            this.model = model;
        }

        Part descendant(String path, BindBudget budget) {
            Part current = this;
            for (int start = 1; start <= path.length();) {
                int slash = path.indexOf('/', start);
                String name = path.substring(start, slash < 0 ? path.length() : slash);
                ModelPart parent = current.model;
                if (!parent.hasChild(name)) {
                    throw new IllegalArgumentException("Unresolvable ModelPart visitor path " + path);
                }
                current = current.children.computeIfAbsent(name, key -> {
                    if (++budget.parts > MAX_BOUND_PARTS) {
                        throw new IllegalArgumentException("ModelPart capture exceeds bound part budget at " + path);
                    }
                    return new Part(parent.getChild(key));
                });
                if (slash < 0) break;
                start = slash + 1;
            }
            return current;
        }

        void emit(PoseStack stack, Frame frame) {
            if (!model.visible) return;
            stack.pushPose();
            model.translateAndRotate(stack);
            if (!model.skipDraw) {
                Matrix4fc matrix = stack.last().pose();
                for (float[] face : faces) frame.polygon(matrix, face);
            }
            for (Part child : children.values()) child.emit(stack, frame);
            stack.popPose();
        }
    }

    private static final class Frame {
        final ParticleSurface.Builder out;
        final Vector3f point = new Vector3f();
        final float r, g, b, a;

        Frame(ParticleSurface.Builder out, int argb) {
            this.out = out;
            r = (argb >>> 16 & 255) / 255f;
            g = (argb >>> 8 & 255) / 255f;
            b = (argb & 255) / 255f;
            a = (argb >>> 24) / 255f;
        }

        // Cube faces are convex. Preserve winding and UV discontinuities at seams.
        void polygon(Matrix4fc matrix, float[] face) {
            Vertex first = vertex(matrix, face, 0);
            Vertex previous = vertex(matrix, face, 5);
            for (int i = 10; i < face.length; i += 5) {
                Vertex next = vertex(matrix, face, i);
                out.triangle(first, previous, next);
                previous = next;
            }
        }

        Vertex vertex(Matrix4fc matrix, float[] f, int i) {
            matrix.transformPosition(f[i], f[i + 1], f[i + 2], point);
            return new Vertex(point.x, point.y, point.z, f[i + 3], f[i + 4], r, g, b, a);
        }
    }
}
