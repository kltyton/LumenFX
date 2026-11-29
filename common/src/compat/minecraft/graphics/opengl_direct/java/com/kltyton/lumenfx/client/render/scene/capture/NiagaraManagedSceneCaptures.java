package com.kltyton.lumenfx.client.render.scene.capture;

import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.ManagedAttachment;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.ManagedComponent;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.ManagedFactory;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.ManagedSettings;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.Pose;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSceneCaptureInputs.View;
import com.kltyton.lumenfx.api.client.parameter.TextureParameter;
import com.kltyton.lumenfx.client.render.texture.NativeColorTarget;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTextureDefinition;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** OpenGL-direct counterpart for Niagara Scene Capture 2D components on MC <26.2. */
public final class NiagaraManagedSceneCaptures implements ManagedFactory, AutoCloseable {
    public static final NiagaraManagedSceneCaptures INSTANCE = new NiagaraManagedSceneCaptures();

    private final Set<Managed> owned = new LinkedHashSet<>();

    private NiagaraManagedSceneCaptures() { }

    @Override
    public ManagedComponent create(String identity, ManagedSettings settings, Pose initialPose) {
        return create(identity, settings, initialPose, null);
    }

    @Override
    public ManagedComponent create(String identity, ManagedSettings settings, Pose initialPose,
                                   @Nullable ManagedAttachment attachment) {
        LumenGpu.assertOnRenderThread();
        var component = new Managed(identity, settings, initialPose);
        owned.add(component);
        return component;
    }

    public void renderPending(ClientLevel level) {
        LumenGpu.assertOnRenderThread();
    }

    @Override
    public void close() {
        LumenGpu.assertOnRenderThread();
        for (var component : java.util.List.copyOf(owned)) {
            component.close();
        }
        owned.clear();
    }

    private final class Managed implements ManagedComponent {
        private final String name;
        private final ManagedSettings settings;
        private final Matrix4f projection;
        private Pose pose;
        private @Nullable Image image;
        private boolean closed;

        Managed(String name, ManagedSettings settings, Pose pose) {
            this.name = name;
            this.settings = settings;
            this.pose = pose;
            this.projection = new Matrix4f();
            if (settings.perspective()) {
                this.projection.setPerspective((float) Math.toRadians(Math.max(1f, settings.fov())),
                        Math.max(1e-4f, (float) settings.width() / Math.max(1, settings.height())), 0.05f, 512f);
            } else {
                float half = Math.max(0.5f, settings.orthoWidth() * 0.005f);
                this.projection.setOrtho(-half, half, -half, half, 0.05f, 512f);
            }
        }

        @Override
        public View view(float deltaSeconds) {
            LumenGpu.assertOnRenderThread();
            if (closed) throw new IllegalStateException("Niagara capture was released: " + name);
            if (image == null) {
                Image initial = new Image(this);
                try {
                    LumenGpu.getDevice().createCommandEncoder().clearColorTexture(
                            initial.view.texture(), new Vector4f(0, 0, 0, 1));
                    image = initial;
                } catch (RuntimeException | Error failure) {
                    initial.dispose();
                    throw failure;
                }
            }
            return new View(pose, projection, settings.perspective(), settings.width(), settings.height(), 1, image);
        }

        @Override
        public void move(Pose value) {
            LumenGpu.assertOnRenderThread();
            this.pose = value;
        }

        @Override
        public void requestCapture() {
            LumenGpu.assertOnRenderThread();
        }

        @Override
        public void close() {
            LumenGpu.assertOnRenderThread();
            if (closed) return;
            closed = true;
            owned.remove(this);
            if (image != null) {
                image.release();
                image = null;
            }
        }
    }

    private static final class Image implements TextureParameter {
        private final LumenGpuTextureView view;
        private final Runnable dispose;
        private int references = 1;

        Image(Managed owner) {
            var settings = owner.settings;
            int format = RenderTargetTextureDefinition.targetFormat(settings.format());
            if (format == 2 || format == 3) {
                var target = new NativeColorTarget(owner.name + " scene capture", settings.width(), settings.height(), format == 3);
                view = target.view();
                dispose = target::close;
            } else {
                var target = new OwnedColorTarget(owner.name + " scene capture", settings.width(), settings.height(),
                        RenderTargetTextureDefinition.gpuFormat(format));
                view = Objects.requireNonNull(target.getColorTextureView());
                dispose = target::close;
            }
        }

        @Override
        public Snapshot resolve() {
            LumenGpu.assertOnRenderThread();
            if (references == 0) return Snapshot.UNBOUND;
            return TextureParameter.snapshot(view, LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
        }

        @Override
        public @Nullable Retention retain(Snapshot snapshot) {
            LumenGpu.assertOnRenderThread();
            if (references == 0 || snapshot.view() != view) return null;
            references++;
            return new Retention(this::release);
        }

        @Override
        public boolean retainsAcrossFrames() { return true; }

        void release() {
            if (--references == 0) dispose();
        }

        void dispose() { dispose.run(); }
    }
}
