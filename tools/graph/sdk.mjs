import {compile} from './compiler.mjs';
export {compile,registry,stages,defaults,compatible,GraphError} from './compiler.mjs';
export {families,capabilities,operationStage} from './registry.mjs';
export {schema} from './schema.mjs';
export {formulaFunctions} from './formula.mjs';
export {smoothKeys,sample,editEventTrack} from './keys.mjs';
export {centerCell,stepKernel} from './kernel.mjs';
export {fieldSampler} from './fields.mjs';
export {analyzeDispatches} from './dispatch.mjs';
export {eventChain} from './event-chain.mjs';
export {createParticlePreview,hostPath,hostDirection,previewCache} from './particles.mjs';
export {openPreviewCache,comparePreviews,previewGraph,maxPreviewBytes} from './scene-cache.mjs';
export {sourceTarget,graphDiagnostics,materialSource} from './diagnostics.mjs';
export {collisionScene,scenePreset} from './scene.mjs';
export {atlasCell,markers,surfaceResponse} from './tracks.mjs';
export {postResponse,previewPost} from './post.mjs';
export {extract,insert,describe,collapse,expand,moduleSpec,librarySpecs,exportDefinition,importDefinition,rewireDefinition} from './modules.mjs';

export {readEfkm,compileEfkm,bindEfkm,bindEfkmPack} from './efk-material.mjs';
export {bindMaterials} from './bind-material.mjs';
export {createShader,shade,swatch} from './shade.mjs';
export {materialNodes,materialLimits,materialSlots} from './material-nodes.mjs';
export {materialTextures,attachTextures,textureBudget} from './texture-assets.mjs';
// Caller-owned LRU for trusted JSON documents, including parameters and budget
// overrides. Invalid/non-JSON values must never hit a cached valid result.
export function createCompiler(capacity=12) {
    if(!Number.isInteger(capacity)||capacity<1||capacity>64)throw new RangeError('Cache size must be 1–64 entries');
    const entries=new Map();
    let hits=0, misses=0;
    return {
        compile(doc,options={}) {
            let cacheable=true;
            const key=JSON.stringify([doc,options],(key,v)=>{
                if(v===undefined || typeof v==='function'||typeof v==='number'&&!Number.isFinite(v))cacheable=false;
                return v;
            });
            if(cacheable&&entries.has(key)) {
                const entry=entries.get(key);
                entries.delete(key);
                entries.set(key,entry);
                hits++;
                return structuredClone(entry);
            }
            misses++;
            const result=compile(doc,options);
            if(cacheable&&key.length<=1048576) {
                if(entries.size===capacity)entries.delete(entries.keys().next().value);
                entries.set(key,structuredClone(result));
            }
            return result;
        },
        stats:()=>({size:entries.size,hits,misses}),
        clear:()=>entries.clear()
    };
}
