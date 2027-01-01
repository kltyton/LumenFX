import {check} from './values.mjs';
import {eventChain} from './event-chain.mjs';

// Conservative whole-buffer hazards inferred from the dispatch declarations.
// Readers of the same immutable input need no edge between them. Keep the
// original command order and report dependencies independently from it.
export function analyzeDispatches(dispatches) {
    const byName=new Map(), hazards=[], costs=new Map();
    for(const [to,pass] of dispatches.entries()) {
        const reads=new Set(pass.reads),writes=new Set(pass.writes);
        const row=costs.get(pass.kernel)??{kernel:pass.kernel,passes:0,groups:0};
        row.passes++;
        row.groups+=pass.groups;
        costs.set(pass.kernel,row);
        for(const name of new Set([...reads,...writes])) {
            const state=byName.get(name)??{name,first:to,last:to,reads:0,writes:0,
                externalInput:reads.has(name),readers:new Set(),writer:undefined};
            state.last=to;
            const edge=(from,kind)=>hazards.push({from,to,name,kind});
            if(reads.has(name)) {
                state.reads++;
                if(state.writer!==undefined)edge(state.writer,'RAW');
            }
            if(writes.has(name)) {
                state.writes++;
                if(state.writer!==undefined)edge(state.writer,'WAW');
                for(const from of state.readers)edge(from,'WAR');
                state.readers.clear();
                state.writer=to;
            } else state.readers.add(to);
            byName.set(name,state);
        }
    }
    const resources=Array.from(byName.values(),({readers,writer,...info})=>info);
    return {resources,hazards,kernels:[...costs.values()].sort((a,b)=>b.groups-a.groups),
        scope:'Whole-buffer dependencies inside this plan only. External inputs and draw consumers need host synchronization.'};
}

// One saturated frame on the analytic path, matched to JsonGpuSimulationEngine,
// JsonPhysicsBatch and JsonPhysicsShader. Keep explicit edges for resource hazards.
export function estimate(effect,budget) {
    let events=0, particles=0, sim=0, sprites=0, ribbons=0;
    let solverNodes=0, solverTiles=0, headers=0, regions=0, boxes=0, iterations=0;
    let hash=false, prepare=false, drawBytes=0, pressurePairs=0, extraHeaders=0, environment=false;
    let ribbonBytes=0,mediumBytes=0,mediumScratchBytes=0;
    const returns=new Map();
    const media=[],domains=new Map(),surfaces=new Map();
    let volumeHistoryBytes=0,vapor=false;
    const separate=[],routes=[];
    const counts=['lights','volumes','decals','splats'].map(k=>effect[k]?.length??0);
    check(counts[3]<=64,'BUDGET','splats','Legacy scene supports at most 64 splats');
    // Scene adapters construct their own emitters with non-analytic routing.
    for (const [index,kind] of ['lights','volumes','decals','splats'].entries()) {
        particles+=counts[index]*(kind==='volumes'?48:4);
        if(counts[index]) separate.push(kind);
    }
    for(const e of effect.emitters) {
        const n=e.max_particles;
        particles+=n;
        // Scene-color capture stays on the compatible route for plain AUTO emitters.
        const scene=!!effect.materials?.[e.material]?.scene_color;
        const policy=e.simulation_policy??(e.gpu_physics?'gpu_required':'auto');
        const reason=e.renderer==='beam'||(e.renderer==='ribbon'&&n>256)?'renderer':
            policy==='cpu_compatible'?'cpu_compatible':scene&&!e.gpu_physics&&policy==='auto'?'scene_auto':null;
        if(scene||e.simulation_policy)routes.push({emitter:e.name,policy,scene,
            simulation:reason?'compatible':'gpu_candidate',required:!!e.gpu_physics||policy==='gpu_required',reason});
        if(reason) {
            separate.push(e.name);
            continue;
        }
        const tiles=Math.ceil(n/64);
        sim+=tiles;
        const p=e.gpu_physics;
        const gas=['smoke','fire'].includes(p?.solver);
        const integrated=gas&&!!(p.orient_grid||p.lights?.length||(p.shadow_steps??5)!==5||
            p.scatter_steps||p.history||p.edge_sensitivity||p.interaction_group);
        const id=p?.interaction_group;
        if(id) {
            const steps=['liquid','boids'].includes(p.solver)?1:p.iterations;
            const key=JSON.stringify([gas,p.radius,p.range,steps]);
            const group=domains.get(id)??{key,gas,count:0};
            check(key===group.key&&(!gas||group.count<4),'GPU_GROUP',e.name,
                'A group needs matching radius, range and solver steps, with at most four gas grids');
            group.count++;
            domains.set(id,group);
            if(gas||p.solver==='liquid') {
                const signature=JSON.stringify([p.resolution,p.spacing,p.iso,p.extinction,p.anisotropy,
                    p.phase_fraction,p.density_ratio,p.tension,p.buoyancy,p.surface_steps,p.phases,
                    ...(gas?[n,p.columns,p.lights,p.shadow_steps,p.scatter_steps,p.scatter_orders,
                        p.orient_grid,p.open_faces,p.history,p.edge_sensitivity,p.external_feed]:[]),
                    ...(p.resolution?[e.material,e.sort_order]:[])]);
                check(!group.signature||group.signature===signature,'GPU_GROUP',e.name,'Incompatible shared medium');
                group.signature=signature;
            }
        }
        if(p?.cloth_surface) {
            const quads=2*(p.columns-1)*(n/p.columns-1),bytes=Math.ceil(quads/4)*4*236;
            mediumBytes+=bytes;
            media.push({name:e.name,solver:p.solver,quads,bytes,capacity:n});
        } else if(p?.resolution) {
            const r=p.resolution,liquid=p.solver==='liquid';
            // GpuPhysics.Medium.maxOutputQuads bounds crossings only, never grid dispatch.
            const threshold=Math.floor(Math.fround(p.iso??.35)*4096);
            const changing=p.phases?.some(row=>row.heat_to!==undefined||row.cool_to!==undefined);
            const quads=liquid?(changing?3*r**3:Math.min(3*r**3,6*Math.floor(n*8*4096/threshold))):r**2;
            const bytes=Math.ceil(quads/4)*4*236;
            mediumBytes+=bytes;
            if(liquid)mediumScratchBytes=Math.max(mediumScratchBytes,r**3*(p.phases?.length?16:p.phase_fraction>0?8:4));
            if(integrated&&p.world_radius>0&&(p.shadow_steps??5)>0)extraHeaders+=p.lights?.length||1;
            const previous=id&&surfaces.get(id);
            if(previous) {
                previous.members.push({name:e.name,capacity:n});
                previous.bytes+=bytes;
                previous.quads+=quads;
            } else {
                const entry={name:e.name,solver:p.solver,resolution:r,quads,bytes,capacity:n};
                if(integrated) {
                    entry.integrated=true;
                    volumeHistoryBytes+=32*r*r;
                }
                if(id){entry.members=[{name:e.name,capacity:n}];surfaces.set(id,entry);}
                media.push(entry);
            }
        } else if(e.renderer==='sprite') {sprites+=tiles;drawBytes+=n*48*4;}
        else {ribbons++;ribbonBytes+=Math.ceil(n*(e.subdivisions??1)/4)*4*236;}
        if(!p) continue;
        if(p.on_event) events++;
        headers++;
        if(p.phases?.length||p.vorticity)extraHeaders+=3+4*(p.phases?.length??0);
        else if(p.tear_ratio)extraHeaders+=2;
        else if(p.bend || p.volume || p.pin_end || p.self_collision || p.phase_fraction) extraHeaders++;
        if(p.vapor) {
            vapor=true;
            extraHeaders+=2;
            if(p.vapor.condense) {
                const previous=returns.get(p.vapor.target)??0;
                check(previous<4,'PHASE',e.name,'At most four return routes per gas grid');
                returns.set(p.vapor.target,previous+1);
                extraHeaders+=previous?2:1;
            }
        }
        if(p.environment || p.wave_drive) extraHeaders++;
        environment ||= !!p.environment;
        if(p.solver==='smoke' || p.solver==='fire') pressurePairs=Math.max(pressurePairs,p.iterations);
        solverNodes+=n;
        solverTiles+=tiles;
        if(p.world_radius>0) {regions++;boxes+=512+(p.entity_collisions?32:0);}
        iterations=Math.max(iterations,['boids','ballistic','liquid'].includes(p.solver)?1:p.iterations);
        hash||=!!p.self_collision || ['contact','boids','liquid','granular'].includes(p.solver);
        prepare||=['liquid','rope','cloth','soft_body','shallow_water','smoke','fire'].includes(p.solver);
    }
    for(const group of domains.values())if(group.count>1&&!group.gas)extraHeaders+=group.count+1;
    check(solverNodes<=65536 && sim<=65535,'BUDGET','solver','Solver slot or dispatch limit exceeded');
    check(regions<=16,'BUDGET','world_radius','More than 16 world regions need separate batches');
    check(mediumBytes+ribbonBytes<=128*1024*1024,'BUDGET','geometry','Reconstruction and ribbon pool exceeds 128 MiB');
    drawBytes+=mediumBytes+ribbonBytes;
    const dispatches=[];
    let last;
    const simulate=(kernel,groups,reads,writes,meta={})=>{
        dispatches.push({kernel,groups,reads,writes,...meta,...(last===undefined?{}:{after:last})});
        last=dispatches.length-1;
    };
    const solve=(pass,iteration)=>{
        const reads=['EmittersBuffer','ParamsBuffer','TilesBuffer','ParticlesBuffer'];
        if(pass>0)reads.push('WorkBuffer');
        const writes=pass===4||pass===8?['ParticlesBuffer']:
            pass===9||pass===10||pass===11?['ParticlesBuffer','WorkBuffer']:['WorkBuffer'];
        simulate('LumenFXJsonPhysics',solverTiles,reads,writes,{pass,iteration});
    };
    if(solverNodes) solve(0,0);
    if(sim) simulate('LumenFXJsonSimStep',sim,['ParticlesBuffer','EmittersBuffer'],['ParticlesBuffer']);
    for(let iteration=0;iteration<iterations;iteration++) {
        solve(1,iteration);
        if(hash)solve(2,iteration);
        if(prepare)solve(3,iteration);
        solve(4,iteration);
    }
    if(vapor){solve(9,0);if(returns.size)solve(11,0);solve(10,0);}
    if(pressurePairs) {
        solve(5,0);
        for(let i=0;i<pressurePairs;i++) {solve(6,i);solve(7,i);}
        solve(8,0);
    }
    if(events)for(const pass of eventChain(effect.emitters).passes)simulate('LumenFXJsonEvents',pass.names.length,
        ['Routes','DefsBuffer','EmittersBuffer','ParticlesBuffer','CurveLutBuffer','WorkBuffer'],['ParticlesBuffer'],
        {depth:pass.depth,phase:pass.phase,targets:pass.names});
    for(const [kind,groups] of [['Sprites',sprites],['Ribbons',ribbons]]) if(groups)
        simulate('LumenFXJsonEmit'+kind,groups,['ParticlesBuffer','EmittersBuffer','DrawCmdBuffer','PoolMetaBuffer'],
            ['OutVerticesBuffer','DrawCmdBuffer']);
    for(const {name,solver,resolution:r,capacity,quads,members,integrated} of media) {
        const run=(pass,items,reads,writes,emitter=name)=>simulate(integrated?'LumenFXJsonVolume':'LumenFXJsonMedium',
            Math.ceil(items/64),['Medium','EmittersBuffer',...reads],writes,{pass,emitter});
        const outputs=['OutVerticesBuffer','DrawCmdBuffer'];
        if(solver==='liquid') {
            run(0,r**3,[],['DensityBuffer']);
            for(const source of members??[{name,capacity}])
                run(1,source.capacity,['ParticlesBuffer','DensityBuffer'],['DensityBuffer'],source.name);
            run(2,r**3,['DensityBuffer','PoolMetaBuffer','DrawCmdBuffer'],outputs);
        } else if(solver==='cloth') {
            run(7,quads/2,['ParticlesBuffer','PoolMetaBuffer','DrawCmdBuffer'],outputs);
        } else if(integrated) {
            run(5,r**2,['ParticlesBuffer','VolumeHistory'],['VolumeHistory']);
            run(6,r**2,['VolumeHistory','PoolMetaBuffer','DrawCmdBuffer'],outputs);
        } else run(solver==='smoke'?3:4,r**2,['ParticlesBuffer','PoolMetaBuffer','DrawCmdBuffer'],outputs);
    }
    const totals={particles,emitters:effect.emitters.length+counts.reduce((a,b)=>a+b,0),lights:counts[0],
        groups:dispatches.reduce((sum,x)=>sum+x.groups,0),stateBytes:particles*64};
    for(const [key,value] of Object.entries(totals)) {
        check(value<=budget[key],'BUDGET','budget.'+key,value+' exceeds '+budget[key]);
    }
    const buffers={particleStride:64,solverStride:96,solverBytes:solverNodes*96,tileBytes:solverTiles*16,
        parameterBytesMax:headers*112+boxes*32+extraHeaders*16+(environment?16+24*48:0),vertexBytes:drawBytes};
    if(volumeHistoryBytes)buffers.volumeHistoryBytes=volumeHistoryBytes;
    if(events) {
        buffers.eventBytes=32*events;
        const passes=dispatches.filter(step=>step.kernel==='LumenFXJsonEvents');
        if(passes.length>1)buffers.eventAlignedBytes256=passes.reduce((offset,step)=>
            Math.ceil(offset/256)*256+step.targets.length*32,0);
    }
    if(media.length||ribbonBytes) Object.assign(buffers,{ribbonBytes,mediumBytes,mediumScratchBytes,
        densityBindingBytes:media.length?Math.max(16,mediumScratchBytes):0,
        sharedGeometryBytes:mediumBytes+ribbonBytes,sharedGeometryLimit:128*1024*1024});
    return {totals,buffers,dispatches,separate,workgroup:64,...(routes.length?{routes}:{}),
        ...(media.length?{media}:{}),
        scope:'Saturated single analytic batch. after is a zero-based dependency. Excludes host-provided surfaces and force fields, pool padding, device alignment and separate render paths.'};
}
