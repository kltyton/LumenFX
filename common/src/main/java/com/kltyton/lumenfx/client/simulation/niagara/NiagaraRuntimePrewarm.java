package com.kltyton.lumenfx.client.simulation.niagara;

import com.kltyton.lumenfx.api.client.NiagaraCacheCapture;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl;
import com.kltyton.lumenfx.api.client.geometry.NiagaraGeometryCollectionInputs;
import com.kltyton.lumenfx.api.client.parameter.ActorComponentInputs;
import com.kltyton.lumenfx.api.client.parameter.NiagaraAudioBackend;
import com.kltyton.lumenfx.api.client.parameter.NiagaraSplineInputs;
import com.kltyton.lumenfx.api.client.parameter.ObjectPropertyInputs;
import com.kltyton.lumenfx.api.client.parameter.TextureParameter;
import com.kltyton.lumenfx.api.client.physics.AuthoredPhysicsFieldComponent;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldGpuData;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldGraph;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterScene;
import com.kltyton.lumenfx.client.component.niagara.NiagaraAutoAttachmentState;
import com.kltyton.lumenfx.client.concurrent.VfxFrameExecutor;
import com.kltyton.lumenfx.client.material.collection.MaterialCollectionInstance;
import com.kltyton.lumenfx.client.playback.AttachmentSamples;
import com.kltyton.lumenfx.client.playback.WorldEffectPlayback;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.depth.HierarchicalSceneDepth;
import com.kltyton.lumenfx.client.render.depth.OpaqueParticleDepthPass;
import com.kltyton.lumenfx.client.render.depth.ParticleCustomDepthRenderer;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.render.hdr.external.DepthTextureCopy;
import com.kltyton.lumenfx.client.render.light.ParticleLightBuffers;
import com.kltyton.lumenfx.client.render.light.ParticleLightRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowGeometry;
import com.kltyton.lumenfx.client.render.math.NativeSceneMath;
import com.kltyton.lumenfx.client.render.mesh.CpuMeshSceneCollector;
import com.kltyton.lumenfx.client.render.mesh.CpuMeshSceneInput;
import com.kltyton.lumenfx.client.render.mesh.MeshDrawSelection;
import com.kltyton.lumenfx.client.render.mesh.MeshLodSelection;
import com.kltyton.lumenfx.client.render.mesh.MeshRendererUniforms;
import com.kltyton.lumenfx.client.render.mesh.MeshView;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteWorldRenderer;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshEmitterSceneData;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshScenePrograms;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshSceneView;
import com.kltyton.lumenfx.client.render.niagara.NiagaraComponentUniforms;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraCpuParticleUpload;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraCpuSpriteCompute;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuArrayRegistry;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuBatchDispatcher;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuBitonicSort;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuCountArena;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuCountReadback;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuCounterRegistry;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuCurveRegistry;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuDataUpload;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuDispatchGrid;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuDispatchParameters;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuIndirectDraw;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuInterfaces;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshCollector;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshDraw;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuParticleBuffers;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuParticleRead;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuPass;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRadixSort;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRendererInfoRegistry;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRibbonDraw;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSimulation;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSortBatch;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSortCollector;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSortKeyGenerator;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteCollector;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteDraw;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteUniforms;
import com.kltyton.lumenfx.client.render.niagara.gpu.channel.NiagaraGpuDataChannelWorlds;
import com.kltyton.lumenfx.client.render.niagara.gpu.mesh.dynamic.NiagaraDynamicDrawGeometry;
import com.kltyton.lumenfx.client.render.niagara.gpu.mesh.dynamic.NiagaraDynamicMeshRenderSource;
import com.kltyton.lumenfx.client.render.niagara.gpu.splat.NiagaraGpuSplatBuilder;
import com.kltyton.lumenfx.client.render.niagara.gpu.texture.target.NiagaraGpuRenderTargets;
import com.kltyton.lumenfx.client.render.niagara.visibility.NiagaraRenderVisibility;
import com.kltyton.lumenfx.client.render.ribbon.RibbonTessellation;
import com.kltyton.lumenfx.client.render.scene.material.MaterialCollectionUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialInstanceUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialPrimitiveFrame;
import com.kltyton.lumenfx.client.render.scene.material.MaterialViewUniforms;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture;
import com.kltyton.lumenfx.client.render.scene.view.SourceViewLod;
import com.kltyton.lumenfx.client.render.temporal.geometry.GeometryMotionRenderer;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionPassPlan;
import com.kltyton.lumenfx.client.render.texture.MaterialInstanceTextures;
import com.kltyton.lumenfx.client.resource.texture.energy.ShadingEnergyTable;
import com.kltyton.lumenfx.client.scene.physics.MinecraftChaosBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.simulation.EffectInstance;
import com.kltyton.lumenfx.client.simulation.EmitterInstance;
import com.kltyton.lumenfx.client.simulation.niagara.bounds.NiagaraMeshBounds;
import com.kltyton.lumenfx.client.simulation.niagara.component.NiagaraMovieSceneLifetime;
import com.kltyton.lumenfx.client.simulation.niagara.decal.NiagaraDecalParticles;
import com.kltyton.lumenfx.client.simulation.niagara.field.NiagaraVectorFieldData;
import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuCountEstimate;
import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuEngineParameters;
import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues;
import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuSpawnInfo;
import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuStageSchedule;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.MinecraftNiagaraCollisionWorld;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraAsyncGpuTraceInstances;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraConsoleVariable;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraDataInterfaceInstances;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraObjectPropertyReader;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.channel.NiagaraDataChannelState;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.debug.NiagaraCpuDebugLines;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.debug.NiagaraPersistentDebugShapes;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.distribution.NiagaraIntDistribution;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.grid.NiagaraGrid2DCollections;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.grid.NiagaraGrid3DCollections;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraSkeletalMeshReader;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraSkeletalMeshWorlds;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.dynamic.NiagaraDynamicMesh;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.physics.NiagaraPhysicsFieldState;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.view.NiagaraViewQueries;
import com.kltyton.lumenfx.client.simulation.niagara.light.NiagaraLightParticles;
import com.kltyton.lumenfx.client.simulation.niagara.material.NiagaraMaterialInstances;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraCollectionSnapshot;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraCollectionWorlds;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraEngineParameters;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraPositionParameters;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraDataInterfaceObject;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraDataSetStoreBinding;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraGpuHostExecutionContext;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraInstanceNumericStores;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraParameterStore;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraParameterStoreSources;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraRendererParameterStores;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraScriptNumericStore;
import com.kltyton.lumenfx.client.simulation.niagara.render.NiagaraEmitterRenderState;
import com.kltyton.lumenfx.client.simulation.niagara.renderer.NiagaraRendererFields;
import com.kltyton.lumenfx.client.simulation.niagara.renderer.NiagaraRendererTransform;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraPlatformSetProxies;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraScalabilityManager;
import com.kltyton.lumenfx.client.simulation.niagara.texture.NiagaraTextureBindings;
import com.kltyton.lumenfx.client.simulation.niagara.volume.NiagaraVolumeInstances;
import com.kltyton.lumenfx.client.transform.NiagaraComponentBounds;
import com.kltyton.lumenfx.client.transform.NiagaraComponentMatrices;
import com.kltyton.lumenfx.client.transform.SceneComponentTransform;
import com.kltyton.lumenfx.compat.LumenOffHeapCopy;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraTiming;
import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import com.kltyton.lumenfx.effect.niagara.collision.NiagaraAsyncGpuTraceDefinition;
import com.kltyton.lumenfx.effect.niagara.mesh.NiagaraSkeletalMeshDefinition;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout;
import com.kltyton.lumenfx.effect.niagara.parameter.store.ScriptParameterStoreDefinition;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraSystemScalability;
import com.kltyton.lumenfx.effect.noise.ImprovedNoise;
import com.kltyton.lumenfx.effect.noise.NiagaraCurlNoise;
import com.kltyton.lumenfx.effect.render.component.ComponentRendererSettings;
import com.kltyton.lumenfx.effect.render.decal.DecalMaterialSettings;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.effect.render.material.MaterialInstanceParameters;
import com.kltyton.lumenfx.effect.render.material.VirtualTextureRead;
import com.kltyton.lumenfx.effect.render.mesh.MeshBatchGeometry;
import com.kltyton.lumenfx.effect.render.mesh.NaniteMaterialSource;
import com.kltyton.lumenfx.effect.render.mesh.SkeletalMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshDistanceField;
import com.kltyton.lumenfx.effect.render.mesh.nanite.NaniteMeshAsset;
import com.kltyton.lumenfx.effect.render.scene.ScenePrimitiveIds;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.buffer.LumenAutoIndexBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.client.render.gpu.LumenTranslucencyComposer;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.render.EffectGpuRenderer;
import com.kltyton.lumenfx.client.render.hdr.external.GlSceneTransfer;
import java.util.stream.Stream;

/**
 * Device- and resource-preparation stage prewarm for Niagara runtime definitions and required cold-start classes.
 *
 * <p>Definition caches (VM plans, parameter-store layouts, store binding pairs, dataset-to-store component bindings,
 * particle renderer layouts, and allocation histories) are refreshed per resource generation so resource reloads
 * prewarm new definitions cleanly while world switches within the same generation reuse already-cached entries.
 * Compile-time-typed runtime class initialization runs once per JVM session when Niagara definitions are present,
 * and never suppresses linkage or initializer failures on required classes.
 */
public final class NiagaraRuntimePrewarm {
    public record DefinitionSummary(int vmPlans, int vmTotal, int storeLayouts, int bindingPairs,
                                    int dataSetBindings, int particleLayouts, int allocHistories,
                                    long elapsedNanos) { }

    public record ClassSummary(boolean executed, int initializedCount, long elapsedNanos) { }

    private static final AtomicBoolean RUNTIME_CLASSES_PREWARMED = new AtomicBoolean(false);

    /**
     * Compile-time-verified core Niagara runtime classes on the cold first-spawn simulation, GPU dispatch, and
     * draw call chains. Linkage or initialization failures are never swallowed.
     */
    private static final List<Class<?>> COMMON_RUNTIME_CLASSES = List.of(
            // Core simulation & component state
            NiagaraCacheCapture.class,
            ComponentValue.class,
            NiagaraComponentControl.class,
            NiagaraGeometryCollectionInputs.class,
            ActorComponentInputs.class,
            NiagaraAudioBackend.class,
            NiagaraSplineInputs.class,
            ObjectPropertyInputs.class,
            TextureParameter.class,
            AuthoredPhysicsFieldComponent.class,
            NiagaraChaosScene.class,
            NiagaraPhysicsField.class,
            PhysicsFieldGpuData.class,
            PhysicsFieldGraph.class,
            NiagaraWaterScene.class,
            NiagaraAutoAttachmentState.class,
            VfxFrameExecutor.class,
            AttachmentSamples.class,
            WorldEffectPlayback.class,
            EffectInstance.class,
            EmitterInstance.class,
            BatchRandom.class,
            NiagaraAgeClock.class,
            NiagaraAllocationHistory.class,
            NiagaraCpuEmitter.class,
            NiagaraCpuRenderData.class,
            NiagaraDisabledEmitter.class,
            NiagaraEmitter.class,
            NiagaraEmitterBounds.class,
            NiagaraEmitterSchedule.class,
            NiagaraEventData.class,
            NiagaraFrame.class,
            NiagaraGpuEmitterState.class,
            NiagaraInterfaces.class,
            NiagaraParameterValues.class,
            NiagaraParticleReadSource.class,
            NiagaraParticles.class,
            NiagaraRendererParameters.class,
            NiagaraSeed.class,
            NiagaraStatelessEmitter.class,
            NiagaraStatelessGpuEmitterState.class,
            NiagaraSystem.class,
            NiagaraSystemPlan.class,
            NiagaraWorldSystemSimulation.class,
            VectorDataSet.class,
            VectorMachine.class,
            NiagaraMeshBounds.class,
            NiagaraMovieSceneLifetime.class,
            NiagaraDecalParticles.class,
            NiagaraVectorFieldData.class,
            MinecraftNiagaraCollisionWorld.class,
            NiagaraAsyncGpuTraceInstances.class,
            NiagaraConsoleVariable.class,
            NiagaraDataInterfaceInstances.class,
            NiagaraObjectPropertyReader.class,
            NiagaraDataChannelState.class,
            NiagaraCpuDebugLines.class,
            NiagaraPersistentDebugShapes.class,
            NiagaraIntDistribution.class,
            NiagaraGrid2DCollections.class,
            NiagaraGrid3DCollections.class,
            NiagaraSkeletalMeshReader.class,
            NiagaraSkeletalMeshWorlds.class,
            NiagaraDynamicMesh.class,
            NiagaraPhysicsFieldState.class,
            NiagaraViewQueries.class,
            NiagaraLightParticles.class,
            NiagaraMaterialInstances.class,
            NiagaraEmitterRenderState.class,
            NiagaraRendererFields.class,
            NiagaraRendererTransform.class,
            NiagaraPlatformSetProxies.class,
            NiagaraScalabilityManager.class,
            NiagaraTextureBindings.class,
            NiagaraVolumeInstances.class,
            NiagaraComponentBounds.class,
            NiagaraComponentMatrices.class,
            SceneComponentTransform.class,
            NiagaraDefinition.class,
            NiagaraTiming.class,
            NiagaraAsyncGpuTraceDefinition.class,
            NiagaraSkeletalMeshDefinition.class,
            NiagaraSystemScalability.class,
            ImprovedNoise.class,
            NiagaraCurlNoise.class,
            // Parameter stores & bindings
            NiagaraCollectionSnapshot.class,
            NiagaraCollectionWorlds.class,
            NiagaraEngineParameters.class,
            NiagaraPositionParameters.class,
            NiagaraDataInterfaceObject.class,
            NiagaraDataSetStoreBinding.class,
            NiagaraGpuHostExecutionContext.class,
            NiagaraInstanceNumericStores.class,
            NiagaraParameterStore.class,
            NiagaraParameterStoreSources.class,
            NiagaraRendererParameterStores.class,
            NiagaraScriptNumericStore.class,
            // GPU simulation, sorting & indirect draw
            ComputeBindings.class,
            NiagaraComponentUniforms.class,
            NiagaraCpuParticleUpload.class,
            NiagaraCpuSpriteCompute.class,
            NiagaraGpuArrayRegistry.class,
            NiagaraGpuBatchDispatcher.class,
            NiagaraGpuBitonicSort.class,
            NiagaraGpuCountArena.class,
            NiagaraGpuCountReadback.class,
            NiagaraGpuCounterRegistry.class,
            NiagaraGpuCurveRegistry.class,
            NiagaraGpuDataUpload.class,
            NiagaraGpuDispatchGrid.class,
            NiagaraGpuDispatchParameters.class,
            NiagaraGpuIndirectDraw.class,
            NiagaraGpuInterfaces.class,
            NiagaraGpuMeshCollector.class,
            NiagaraGpuMeshDraw.class,
            NiagaraGpuParticleBuffers.class,
            NiagaraGpuParticleRead.class,
            NiagaraGpuPass.class,
            NiagaraGpuRadixSort.class,
            NiagaraGpuRendererInfoRegistry.class,
            NiagaraGpuRibbonDraw.class,
            NiagaraGpuSimulation.class,
            NiagaraGpuSortBatch.class,
            NiagaraGpuSortCollector.class,
            NiagaraGpuSortKeyGenerator.class,
            NiagaraGpuSpriteCollector.class,
            NiagaraGpuSpriteDraw.class,
            NiagaraGpuSpriteUniforms.class,
            NiagaraGpuDataChannelWorlds.class,
            NiagaraDynamicDrawGeometry.class,
            NiagaraDynamicMeshRenderSource.class,
            NiagaraGpuSplatBuilder.class,
            NiagaraGpuRenderTargets.class,
            NiagaraRenderVisibility.class,
            NiagaraGpuCountEstimate.class,
            NiagaraGpuEngineParameters.class,
            NiagaraGpuParameterValues.class,
            NiagaraGpuSpawnInfo.class,
            NiagaraGpuStageSchedule.class,
            // Rendering & GPU backend primitives
            MaterialCollectionInstance.class,
            EffectFrame.class,
            EffectMesh.class,
            EffectMeshBuilder.class,
            GlSceneTransfer.class,
            HierarchicalSceneDepth.class,
            OpaqueParticleDepthPass.class,
            ParticleCustomDepthRenderer.class,
            WorldHdrCapture.class,
            DepthTextureCopy.class,
            ParticleLightBuffers.class,
            ParticleLightRenderer.class,
            PointShadowSceneRenderer.class,
            ParticleShadowGeometry.class,
            NativeSceneMath.class,
            CpuMeshSceneCollector.class,
            CpuMeshSceneInput.class,
            MeshDrawSelection.class,
            MeshLodSelection.class,
            MeshRendererUniforms.class,
            MeshView.class,
            NaniteWorldRenderer.class,
            MeshEmitterSceneData.class,
            MeshScenePrograms.class,
            MeshSceneView.class,
            RibbonTessellation.class,
            MaterialCollectionUniforms.class,
            MaterialInstanceUniforms.class,
            MaterialPrimitiveFrame.class,
            MaterialViewUniforms.class,
            OpaqueParticleSurfaces.class,
            SceneSurfaceCapture.class,
            SourceViewLod.class,
            GeometryMotionRenderer.class,
            ParticleMotionPassPlan.class,
            MaterialInstanceTextures.class,
            ShadingEnergyTable.class,
            MinecraftChaosBridge.class,
            MinecraftPhysicsFieldBridge.class,
            ComponentRendererSettings.class,
            DecalMaterialSettings.class,
            ParticleLight.class,
            MaterialInstanceParameters.class,
            VirtualTextureRead.class,
            MeshBatchGeometry.class,
            NaniteMaterialSource.class,
            SkeletalMeshAsset.class,
            StaticMeshAsset.class,
            StaticMeshDistanceField.class,
            NaniteMeshAsset.class,
            ScenePrimitiveIds.class,
            LumenOffHeapCopy.class,
            LumenScissorState.class,
            LumenAutoIndexBuffer.class,
            LumenIndexType.class,
            LumenProjectionType.class,
            LumenFramePipeline.class,
            LumenGpuTexturePool.class,
            LumenTranslucencyComposer.class
    );

    static final List<Class<?>> REQUIRED_RUNTIME_CLASSES = Stream.concat(
            COMMON_RUNTIME_CLASSES.stream(),
            BackendPrewarmClasses.CLASSES.stream()
    ).toList();

    /**
     * Prewarms immutable per-definition Niagara caches (VM plans, parameter-store layouts including recursive
     * initial/instance sources, store binding pairs, dataset-to-store component bindings, particle renderer
     * layouts, and allocation histories) for the active resource generation.
     */
    public static DefinitionSummary prewarmDefinitions(Collection<EffectDefinition> definitions) {
        long startNs = System.nanoTime();
        int vmPlans = 0;
        int vmTotal = 0;
        int storeLayouts = 0;
        int bindingPairs = 0;
        int dataSetBindings = 0;
        int particleLayouts = 0;
        int allocHistories = 0;
        Set<ScriptParameterStoreDefinition> visitedStores = Collections.newSetFromMap(new IdentityHashMap<>());
        int[] counters = new int[2]; // [0] = storeLayouts, [1] = bindingPairs
        for (var effect : definitions) {
            var niagara = effect.niagara();
            if (niagara == null) continue;
            NiagaraSystemPlan.prewarm(effect);
            vmTotal += 2;
            if (VectorMachine.prewarm(niagara.systemSpawn())) vmPlans++;
            if (VectorMachine.prewarm(niagara.systemUpdate())) vmPlans++;
            prewarmScriptStore(niagara.systemSpawn(), visitedStores, counters);
            prewarmScriptStore(niagara.systemUpdate(), visitedStores, counters);

            NiagaraParameterLayout spawnStoreLayout = niagara.systemSpawn().parameterStore() != null
                    ? niagara.systemSpawn().parameterStore().layout() : null;
            NiagaraParameterLayout updateStoreLayout = niagara.systemUpdate().parameterStore() != null
                    ? niagara.systemUpdate().parameterStore().layout() : null;
            NiagaraParameterLayout instanceLayout = null;
            boolean instanceRedirect = false;
            NiagaraParameterLayout overrideLayout = null;
            var instanceStores = niagara.instanceStores();
            if (instanceStores != null) {
                instanceLayout = instanceStores.instance().layout();
                instanceRedirect = true;
                overrideLayout = instanceStores.override().layout();
                if (NiagaraParameterStore.prewarm(instanceLayout, true)) counters[0]++;
                if (NiagaraParameterStore.prewarm(overrideLayout, false)) counters[0]++;
                if (NiagaraParameterStore.prewarmBinding(overrideLayout, false, instanceLayout, true)) counters[1]++;
                var numericOverride = NiagaraInstanceNumericStores.prewarm(instanceStores);
                if (numericOverride != null) {
                    if (NiagaraParameterStore.prewarm(numericOverride.layout(), false)) counters[0]++;
                    if (NiagaraParameterStore.prewarmBinding(numericOverride.layout(), false, instanceLayout, true)) counters[1]++;
                }
            } else if (niagara.instanceNumeric() != null) {
                instanceLayout = niagara.instanceNumeric().layout();
                instanceRedirect = true;
                overrideLayout = niagara.instanceNumeric().layout();
                if (NiagaraParameterStore.prewarm(instanceLayout, false)) counters[0]++;
                if (NiagaraParameterStore.prewarm(instanceLayout, true)) counters[0]++;
                if (NiagaraParameterStore.prewarmBinding(overrideLayout, false, instanceLayout, true)) counters[1]++;
            }
            if (instanceLayout != null) {
                if (NiagaraDataSetStoreBinding.prewarm(instanceLayout, instanceRedirect, niagara.spawnInputLayout())) {
                    dataSetBindings++;
                }
                if (NiagaraDataSetStoreBinding.prewarm(instanceLayout, instanceRedirect, niagara.updateInputLayout())) {
                    dataSetBindings++;
                }
            }

            for (var emitter : niagara.emitters()) {
                NiagaraParameterLayout gpuCombinedLayout = null;
                if (emitter.simulation() instanceof NiagaraDefinition.CpuSimulation cpu) {
                    vmTotal += 2;
                    if (VectorMachine.prewarm(cpu.spawn())) vmPlans++;
                    if (VectorMachine.prewarm(cpu.update())) vmPlans++;
                    prewarmScriptStore(cpu.spawn(), visitedStores, counters);
                    prewarmScriptStore(cpu.update(), visitedStores, counters);
                    if (NiagaraEmitter.prewarmAllocationHistory(emitter)) allocHistories++;
                } else if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                    NiagaraGpuEmitterState.prewarmMetadata(emitter);
                    boolean hasCombined = gpu.parameterStore() != null || gpu.metadataView().has("execution_store");
                    NiagaraGpuParameterValues.prewarm(gpu.metadataView(), hasCombined);
                    prewarmStoreDef(gpu.parameterStore(), visitedStores, counters);
                    if (gpu.parameterStore() != null) {
                        gpuCombinedLayout = gpu.parameterStore().layout();
                        if (NiagaraDataSetStoreBinding.prewarm(gpuCombinedLayout, false, niagara.systemLayout())) {
                            dataSetBindings++;
                        }
                        if (instanceLayout != null
                                && NiagaraParameterStore.prewarmBinding(instanceLayout, instanceRedirect, gpuCombinedLayout, false)) {
                            counters[1]++;
                        }
                    }
                    for (var hostCtx : gpu.hostContexts()) {
                        prewarmStoreDef(hostCtx.parameters(), visitedStores, counters);
                    }
                }
                for (var handler : emitter.eventHandlers()) {
                    if (handler.program() != null) {
                        vmTotal++;
                        if (VectorMachine.prewarm(handler.program())) vmPlans++;
                        prewarmScriptStore(handler.program(), visitedStores, counters);
                    }
                }
                var rendererDefaults = emitter.rendererBindings();
                if (rendererDefaults != null) {
                    NiagaraParameterLayout compiledLayout = NiagaraRendererParameterStores.resolvedCompiledLayout(rendererDefaults);
                    NiagaraParameterLayout requiredLayout = NiagaraRendererParameterStores.resolvedRequiredLayout(rendererDefaults);
                    if (NiagaraParameterStore.prewarm(compiledLayout, false)) counters[0]++;
                    if (NiagaraParameterStore.prewarm(requiredLayout, false)) counters[0]++;
                    if (NiagaraParameterStore.prewarmBinding(compiledLayout, false, requiredLayout, false)) counters[1]++;
                    if (NiagaraParameterStore.prewarmBinding(spawnStoreLayout, false, requiredLayout, false)) counters[1]++;
                    if (NiagaraParameterStore.prewarmBinding(updateStoreLayout, false, requiredLayout, false)) counters[1]++;
                    if (NiagaraParameterStore.prewarmBinding(instanceLayout, instanceRedirect, requiredLayout, false)) counters[1]++;
                    if (NiagaraParameterStore.prewarmBinding(overrideLayout, false, requiredLayout, false)) counters[1]++;
                    if (NiagaraParameterStore.prewarmBinding(gpuCombinedLayout, false, requiredLayout, false)) counters[1]++;
                    if (NiagaraDataSetStoreBinding.prewarm(requiredLayout, false, niagara.systemLayout())) {
                        dataSetBindings++;
                    }
                }
                for (var binding : emitter.renderers()) {
                    EmitterDefinition emitterDef = effect.niagaraRenderer(binding.name());
                    if (emitterDef == null) continue;
                    var kind = emitterDef.renderer();
                    if (kind == EmitterDefinition.Renderer.SPRITE
                            || kind == EmitterDefinition.Renderer.RIBBON
                            || kind == EmitterDefinition.Renderer.MESH
                            || kind == EmitterDefinition.Renderer.LIGHT) {
                        boolean ribbon = kind == EmitterDefinition.Renderer.RIBBON;
                        boolean mesh = kind == EmitterDefinition.Renderer.MESH;
                        if (NiagaraParticles.prewarm(emitter, binding, ribbon, mesh)) particleLayouts++;
                    }
                }
            }
        }
        storeLayouts = counters[0];
        bindingPairs = counters[1];
        return new DefinitionSummary(vmPlans, vmTotal, storeLayouts, bindingPairs, dataSetBindings,
                particleLayouts, allocHistories, System.nanoTime() - startNs);
    }

    private static void prewarmScriptStore(@Nullable VectorProgram program,
                                           Set<ScriptParameterStoreDefinition> visited, int[] counters) {
        if (program != null) prewarmStoreDef(program.parameterStore(), visited, counters);
    }

    private static void prewarmStoreDef(@Nullable ScriptParameterStoreDefinition storeDef,
                                        Set<ScriptParameterStoreDefinition> visited, int[] counters) {
        if (storeDef == null || !visited.add(storeDef)) return;
        if (NiagaraParameterStore.prewarm(storeDef.layout(), false)) counters[0]++;
        for (var source : storeDef.initialSources()) {
            prewarmStoreDef(source.definition(), visited, counters);
            if (source.boundOffsets() == null
                    && NiagaraParameterStore.prewarmBinding(source.definition().layout(), false, storeDef.layout(), false)) {
                counters[1]++;
            }
        }
        for (var source : storeDef.instanceSources()) {
            prewarmStoreDef(source.definition(), visited, counters);
            if (source.boundOffsets() == null
                    && NiagaraParameterStore.prewarmBinding(source.definition().layout(), false, storeDef.layout(), false)) {
                counters[1]++;
            }
        }
    }

    /**
     * Initializes the compile-time-verified core Niagara runtime classes once per JVM session so their JAR
     * decompression, bytecode transformation, and static initializers run during device/resource preparation
     * rather than inside the first combat frame.
     */
    public static ClassSummary prewarmRuntimeClassesOnce() {
        if (!RUNTIME_CLASSES_PREWARMED.compareAndSet(false, true)) {
            return new ClassSummary(false, 0, 0L);
        }
        long startNs = System.nanoTime();
        Set<Class<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        int initialized = initializeRequiredClasses(REQUIRED_RUNTIME_CLASSES, visited);
        initialized += initializeRequiredClasses(NiagaraGpuSimulation.packagePrewarmClasses(), visited);
        initialized += initializeRequiredClasses(NiagaraGpuEngineParameters.packagePrewarmClasses(), visited);
        initialized += initializeRequiredClasses(NiagaraRenderVisibility.packagePrewarmClasses(), visited);
        initialized += initializeRequiredClasses(NiagaraSkeletalMeshReader.packagePrewarmClasses(), visited);
        initialized += initializeRequiredClasses(EffectGpuRenderer.packagePrewarmClasses(), visited);
        // Prime JDK primitives observed on the first-spawn path (SplittableRandom + off-heap Foreign Memory copy).
        new SplittableRandom(0L).nextLong();
        ByteBuffer scratch = ByteBuffer.allocateDirect(Float.BYTES);
        LumenOffHeapCopy.ofBuffer(scratch).copyFloats(new float[] { 0.0f }, 0, 0L, 1);
        return new ClassSummary(true, initialized, System.nanoTime() - startNs);
    }

    /**
     * Runs static initialization on every compile-time-typed class in {@code classes} and its declared nested
     * classes. Any {@link LinkageError} or {@link ExceptionInInitializerError} propagates immediately so broken
     * required runtime paths are never masked.
     */
    static int initializeRequiredClasses(List<Class<?>> classes) {
        return initializeRequiredClasses(classes, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static int initializeRequiredClasses(List<Class<?>> classes, Set<Class<?>> visited) {
        int initialized = 0;
        for (Class<?> cls : classes) {
            initialized += initializeClassTree(cls, visited);
        }
        return initialized;
    }

    private static int initializeClassTree(Class<?> cls, Set<Class<?>> visited) {
        if (!visited.add(cls)) return 0;
        try {
            Class.forName(cls.getName(), true, cls.getClassLoader());
        } catch (ClassNotFoundException impossible) {
            throw new IllegalStateException("Compile-time-typed required runtime class vanished: " + cls.getName(),
                    impossible);
        }
        int count = 1;
        for (Class<?> nested : cls.getDeclaredClasses()) {
            count += initializeClassTree(nested, visited);
        }
        return count;
    }

    static boolean isRuntimeClassesPrewarmed() {
        return RUNTIME_CLASSES_PREWARMED.get();
    }
}
