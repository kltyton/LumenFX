import {check, literal, sample, expression} from './values.mjs';
import {program,parseFormula} from './formula.mjs';
import {mediumPorts} from './registry.mjs';

// Only numbers validated by the type system become GLSL tokens. Texture IDs
// remain values in the material table and never enter shader source.
function fragment(p,path) {
    const line=['vec4 texel = texture(uTex, vUv);','float mask = 1.0;'];
    function channel({slot}) {
        const [base,axis]=slot.split('_');
        if(axis) return ({custom:'effectCustom',particle:'effectParticle',world:'vWorldPos',texture:'texel'})[base]+'.'+axis;
        return ({time:'uTime',u:'vUv.x',v:'vUv.y',red:'vColor.r',green:'vColor.g',blue:'vColor.b',alpha:'vColor.a'})[slot];
    }
    if (p.mask!=='texture') {
        line.push('float r = length(vUv * 2.0 - 1.0);');
        if (p.mask==='ring') line.push('r = abs(r - '+p.ring.toExponential(8)+');');
        const width=p.softness.toExponential(8);
        const edge=p.mask==='ring'?width:'1.0';
        line.push('mask = 1.0 - smoothstep('+edge+' - '+width+', '+edge+', r);');
    }
    if (p.pulse) line.push('mask *= 0.75 + 0.25 * sin(6.2831853 * '+p.pulse.toExponential(8)+' * uTime + effectParticle.y * 6.2831853);');
    line.push('fragColor = vColor * texel;', 'fragColor.a *= mask;');
    const {lines,values}=program([p.emission,p.alpha,p.red,p.green,p.blue],channel,path,64);
    line.push(...lines);
    if(p.emission!==1) line.push('fragColor.rgb *= max(0.0, '+values[0]+');');
    if(p.alpha!==1) line.push('fragColor.a *= clamp('+values[1]+', 0.0, 1.0);');
    if(p.red!==1||p.green!==1||p.blue!==1)line.push('fragColor.rgb *= max(vec3(0.0), vec3('+values.slice(2).join(', ')+'));');
    if (p.blend==='premultiplied') line.push('fragColor.rgb *= fragColor.a;');
    return line.join('\n');
}

function surface(op,{source,...config},path) {
    switch(op) {
        case 'surface_base': return {material:config,wetness:{enabled:false}};
        case 'surface_merge':
            check(!source.block_merge,'DUPLICATE_WRITE',path,'Merge policy already set');
            return {...source,block_merge:{enabled:true,...config}};
        case 'surface_wet':
            check(!source.wetness.enabled,'DUPLICATE_WRITE',path,'Wet response already set');
            return {...source,wetness:{enabled:true,...config}};
        case 'surface_map':
            check(!source.textures?.[config.slot],'DUPLICATE_WRITE',path,'Texture slot already bound');
            return {...source,textures:{...source.textures,[config.slot]:config.texture}};
        case 'entity_surface': {
            const {entity,resolution,...other}=config;
            check((resolution&(resolution-1))===0,'RESOLUTION',path+'.in.resolution','Expected a power of two');
            check(!source.textures?.connected_normal||source.block_merge?.smooth_connected_normals,
                'MERGE',path,'Connect surface_merge with smooth_connected_normals for a connected normal map');
            return {targets:{entities:[entity]},resolution,...other,...source};
        }
    }
}

function scaledRate(a,b,path) {
    if(a===1)return b;
    if(b===1)return a;
    if(a===0||b===0)return 0;
    return expression('multiply',a,b,path);
}

export function lower(node,p,source,path,body) {
    if(node.op.startsWith('surface_')||node.op==='entity_surface')return surface(node.op,p,path);
    if(node.op==='splat_cloud')return p.points.map((position,i)=>{
        const f=i/Math.max(1,p.points.length-1);
        const size=sample(p.size,f),scale=p.scale.map(s=>s*size);
        check(size>0&&p.scale.every(s=>s>0),'SCALE',path,'Expected positive scale and size');
        const color=p.tint.stops?[0,1,2,3].map(k=>sample(p.tint.stops,f,key=>key.color[k])):p.tint;
        return {position,scale:literal(scale,{type:'vec3'},path),color,rotation:p.rotation};
    });
    if(node.op==='channel'||node.op==='expression')return p;
    if(node.op==='formula'||node.op==='compute')return parseFormula(p,path+'.in');
    if(node.op==='grid_read')return {slot:p.slot,offset:[p.dx,p.dy,p.dz],edge:p.edge};
    if(node.op==='read') {
        check(!p.offset || p.slot.length===1,'OFFSET',path+'.in.offset','Offsets require a state component');
        return p;
    }
    if (node.op==='material') return {
        blend:p.blend, hdr:p.hdr, textures:{Sampler0:p.texture}, parameters:[0,p.gain,0,0],
        custom_glsl:body??fragment(p,path), depth_test:true, depth_write:p.depth_write, cull:false
    };
    if (['light','splat','volume','decal'].includes(node.op)) return p;
    if(node.op==='system_clock')return {...p,multiplier:1};
    if(node.op==='system_envelope')return {...p.clock,multiplier:scaledRate(p.clock.multiplier,p.multiplier,path)};
    if(node.op==='clocked_emitter') {
        const {clock:{duration,delay,loop,multiplier},rate}=p;
        p={...p,duration,delay,loop,rate:scaledRate(rate,multiplier,path)};
    }
    if (node.op==='emitter'||node.op==='clocked_emitter') return {
        fields:{duration:p.duration, loop:p.loop, rate:p.rate, max_particles:p.capacity, delay:p.delay, local_space:p.local,
            ...(p.simulation_policy==='default'?{}:{simulation_policy:p.simulation_policy})},
        modules:[node.op]
    };
    const e={...source.fields};
    const op=node.op;
    check(['force','burst','trigger'].includes(op) || !source.modules.includes(op),'DUPLICATE_WRITE',path,'Module already set: '+op);
    const {source:ignored,...settings}=p;
    switch (op) {
        case 'distance_emit':
            Object.assign(e,settings);
            break;
        case 'trigger':
        case 'burst': {
            const events=op==='trigger'?p.events:[settings];
            check(events.every(b=>b.time<e.duration),'TIME',path,'Burst starts outside emitter lifetime');
            check((op!=='trigger'&&!source.modules.includes('trigger'))||(e.bursts?.length??0)+events.length<=256,
                'EVENT_BUDGET',path,'Event track exceeds 256 markers');
            e.bursts=[...(e.bursts??[]),...events].sort((a,b)=>a.time-b.time);
            break;
        }
        case 'shape':
            check(p.size.every(x=>x>=0),'SHAPE',path,'Negative half size');
            e.shape={type:p.kind, size:p.size, surface:p.surface, angle:p.angle};
            break;
        case 'initialize':
            Object.assign(e,{lifetime:p.lifetime, start_speed:p.speed, start_direction:p.direction, width:p.width,
                height:p.height, rotation:p.rotation, mass:p.mass, start_color:p.tint});
            break;
        case 'force':
            e.acceleration=literal(p.acceleration.map((x,i)=>x+(e.acceleration?.[i]??0)),{type:'vec3'},path);
            break;
        case 'motion':
            Object.assign(e,{drag:p.drag, angular_velocity:p.spin, force_over_life:[p.x,p.y,p.z]});
            break;
        case 'custom': e.custom_data=[p.x,p.y,p.z,p.w]; break;
        case 'sample_field':
        case 'noise': {
            check(!e.noise,'DUPLICATE_WRITE',path,'The runtime has one noise or vector field slot per emitter');
            if(op==='sample_field') {
                const {grid,...sampling}=settings;
                e.noise={mode:'vector_field',field:grid,...sampling};
            } else e.noise=settings;
            break;
        }
        case 'physics': {
            check(e.simulation_policy!=='cpu_compatible','SIMULATION_POLICY',path+'.in.source',
                'GPU physics requires a GPU-capable emitter policy');
            const gas=['smoke','fire'].includes(p.solver);
            check(!p.interaction_group||(!e.local_space&&(gas?p.resolution>0:
                ['contact','boids','liquid','granular'].includes(p.solver))),
                'GPU_GROUP',path,'Groups require world-space neighbours or reconstructed gas');
            check(!p.open_faces||gas||(p.solver==='shallow_water'&&!(p.open_faces&12)),
                'MEDIUM',path,'Use grid outlets only. Shallow water has no Y faces');
            check(!p.external_feed||gas,'MEDIUM',path,'External feed requires a gas grid');
            check(p.scatter_orders===1||p.scatter_steps>0,'MEDIUM',path,'Set scatter steps before adding more orders');
            check(!(p.scatter_steps||p.orient_grid||p.shadow_steps!==5||p.history||p.edge_sensitivity)||
                (gas&&p.resolution>0),'MEDIUM',path,'Volume optics require reconstructed smoke or fire');
            check(!p.vorticity||p.solver==='liquid','MEDIUM',path,'Vorticity requires liquid');
            check(!p.surface_steps||(p.solver==='liquid'&&p.resolution>0),'MEDIUM',path,'Thickness needs reconstructed liquid');
            check(!p.tear_ratio||(p.tear_ratio>=1.01&&['rope','cloth'].includes(p.solver)),
                'LATTICE',path,'Use a strain ratio of at least 1.01 on rope or cloth');
            check(!p.cloth_surface||(p.solver==='cloth'&&!e.local_space&&p.columns>=2&&
                e.max_particles>=2*p.columns&&e.max_particles%p.columns===0),
                'LATTICE',path,'Surface needs a world-space cloth with complete rows');
            check(!p.resolution||(p.resolution>=8&&(p.solver==='liquid'?p.resolution<=48:['smoke','fire'].includes(p.solver))),
                'MEDIUM',path+'.in.resolution','Use 0, 8–48 for liquid, or 8–128 for smoke and fire');
            check(!p.resolution||!e.local_space,'SPACE',path,'Reconstruction requires world space');
            check(p.solver==='liquid'||(!p.phase_fraction&&p.density_ratio===1&&!p.tension&&!p.buoyancy),
                'MEDIUM',path,'Phase settings require liquid');
            for(const [k,port] of Object.entries(mediumPorts))if(p[k]===port.value)delete settings[k];
            check(p.range>=2*p.radius && p.wind.every(x=>Math.abs(x)<=256),'RANGE',path,'Check range ≥ diameter and wind components ±256');
            check(!['cloth','soft_body'].includes(p.solver) || p.columns<=e.max_particles,'COLUMNS',path,'Constraint columns exceed particle capacity');
            check(!p.wave_drive || p.solver==='shallow_water','SPACE',path,'Wave drive requires shallow_water');
            check(!(p.pin_end || p.bend) || ['rope','cloth'].includes(p.solver),
                'LATTICE',path,'pin_end and bend require rope or cloth');
            check(!p.self_collision || ['rope','cloth','soft_body'].includes(p.solver),
                'LATTICE',path,'self_collision requires a lattice solver');
            check(!p.volume || p.solver==='soft_body','LATTICE',path,'volume requires soft_body');
            for(const key of ['bend','volume','pin_end','self_collision']) if(!p[key]) delete settings[key];
            if(!p.wave_drive) delete settings.wave_drive;
            if(!p.environment) delete settings.environment;
            check(!(p.world_radius || p.environment) || !e.local_space,'SPACE',path,'World sampling requires world space');
            check(!p.entity_collisions || p.world_radius>0,'SPACE',path,'Entity collision requires a world radius');
            if(['soft_body','shallow_water','smoke','fire'].includes(p.solver)) {
                const layer=p.solver==='shallow_water'?p.columns:p.columns*p.columns;
                check(p.columns>=2 && e.max_particles>=2*layer && e.max_particles%layer===0,
                    'COLUMNS',path,'Grid must contain at least two complete rows or layers');
            }
            if(!p.entity_collisions) delete settings.entity_collisions;
            e.gpu_physics=settings;
            break;
        }
        case 'phase_table': {
            const liquid=e.gpu_physics;
            check(liquid?.solver==='liquid'&&!liquid.phase_fraction&&!liquid.tension&&
                (liquid.density_ratio??1)===1,'PHASE',path,'Use liquid without legacy phase fraction, tension or density ratio');
            check(p.inlet_phase<p.phases.length,'PHASE',path+'.in.inlet_phase','No such phase');
            e.gpu_physics={...liquid,...settings};
            break;
        }
        case 'volume_lights':
            check(['smoke','fire'].includes(e.gpu_physics?.solver)&&e.gpu_physics.resolution,
                'MEDIUM',path,'Volume lights need a reconstructed gas grid');
            e.gpu_physics={...e.gpu_physics,lights:p.lights};
            break;
        case 'vaporize':
            check(e.gpu_physics?.phases?.[p.phase]&&!e.local_space,
                'PHASE',path+'.in.phase','Select a phase in a world-space liquid phase table');
            check(['smoke','fire'].includes(p.grid?.gpu_physics?.solver)&&!p.grid.local_space,
                'MEDIUM',path+'.in.grid','Connect a world-space smoke or fire render');
            e.gpu_physics={...e.gpu_physics,vapor:{target:p.grid.name,phase:p.phase,density:p.density}};
            if(p.condense_phase>=0) {
                const {phases,inlet_phase=-1}=e.gpu_physics, dst=phases[p.condense_phase];
                check(dst&&p.phase!==p.condense_phase,'PHASE',path+'.in.condense_phase','Select a distinct liquid phase');
                check(dst.heat_to!==p.phase||p.below<dst.heat_above,'PHASE',path+'.in.below','Cool below boiling');
                const mass=Math.min(...phases.filter((v,k)=>inlet_phase<0?v.fraction>0:k===inlet_phase).map(v=>v.density??1));
                check(Math.round(mass*p.density*65536)<=(4-p.reserve)*65536,
                    'PHASE',path+'.in.reserve','No inlet parcel fits above the reserve');
                e.gpu_physics.vapor.condense={phase:p.condense_phase,below:p.below,reserve:p.reserve};
            }
            break;
        case 'world_contacts':
        case 'lattice_constraints': {
            const physics=e.gpu_physics;
            check(physics,'SOLVER',path,'Connect a physics node before this stage');
            if(op==='world_contacts')check(!e.local_space,'SPACE',path,'World contacts require world space');
            else {
                const soft=physics.solver==='soft_body';
                check(soft||['cloth','rope'].includes(physics.solver),'LATTICE',path,'Use cloth, rope or soft_body');
                check(soft?!(p.bend||p.pin_end):!p.volume,'LATTICE',path,'Bend and pin need rope or cloth, volume needs soft_body');
            }
            const next={...physics};
            for(const [key,value] of Object.entries(settings)) {
                const explicit=Object.hasOwn(node.in??{},key);
                if(source.physicsKeys?.includes(key)) {
                    check(!explicit||value===(physics[key]??(typeof value==='boolean'?false:0)),
                        'DUPLICATE_WRITE',path+'.in.'+key,'Already set on physics');
                    continue;
                }
                if(value||!['bend','volume','pin_end','self_collision','entity_collisions'].includes(key))next[key]=value;
            }
            if(op==='world_contacts')check(next.world_radius>0,'DUPLICATE_WRITE',path,'Remove explicit world_radius=0 from physics');
            e.gpu_physics=next;
            break;
        }
        case 'on_port':
        case 'on_event': {
            const external=node.op==='on_port', input=p.parent?.gpu_physics;
            check(external || input && !p.parent.local_space &&
                !['smoke','fire','shallow_water'].includes(input.solver) &&
                (p.type!=='collision'||input.world_radius>0),'EVENT_SOURCE',path+'.in.parent',
                'Connect a world-space particle render. Collision requires world_radius');
            check(e.gpu_physics?.solver==='ballistic' && !e.local_space && e.max_particles<=4096 &&
                e.rate===0 && !e.bursts?.length && !e.distance_spacing,'EVENT_TARGET',path+'.in.source',
                'Use a world-space ballistic pool of at most 4096 slots with zero rate and no bursts');
            e.gpu_physics={...e.gpu_physics,on_event:{...(external?{source:p.port,external:true}:{source:p.parent.name}),type:p.type,limit:p.limit,
                inherit_velocity:p.inherit_velocity,min_speed:p.min_speed}};
            break;
        }
        case 'animate': e.size_over_life=p.size; e.color=p.color; break;
        case 'flipbook':
            check(p.columns*p.rows<=65536&&p.row<p.rows,'ATLAS',path,'Invalid atlas row or more than 65536 cells');
            Object.assign(e,{atlas_columns:p.columns,atlas_rows:p.rows,atlas_row:p.row,atlas_frame:p.frame});
            break;
        case 'render':
            check(e.simulation_policy!=='gpu_required'||p.kind==='sprite'||(p.kind==='ribbon'&&e.max_particles<=256),
                'SIMULATION_POLICY',path+'.in.kind','GPU_REQUIRED needs a sprite or a ribbon with at most 256 slots');
            check(!(e.gpu_physics?.resolution||e.gpu_physics?.cloth_surface)||p.kind==='sprite','RENDERER',path,'Reconstruction requires a sprite source');
            check(!p.material.depth_write || (p.material.blend==='alpha' && (e.gpu_physics?.cloth_surface || (e.gpu_physics?.solver==='liquid' && e.gpu_physics.resolution>0))),
                'DEPTH_WRITE',path+'.in.material','Depth writes require alpha-blended liquid or cloth reconstruction');
            check(!e.atlas_columns||p.kind==='sprite','ATLAS',path,'Flipbooks require sprite rendering');
            check(!e.gpu_physics?.on_event || p.kind==='sprite','EVENT_TARGET',path,'Event targets must render sprites');
            check(!e.gpu_physics || p.kind!=='beam','RENDERER',path,'Physics requires sprites or ribbons');
            check(!e.gpu_physics || p.kind!=='ribbon' || e.max_particles<=256,'RENDERER',path,'GPU ribbons support at most 256 slots');
            check(p.kind==='sprite' || !['soft_body','shallow_water','smoke','fire'].includes(e.gpu_physics?.solver),
                'RENDERER',path,'Grid solvers require sprites');
            return {...e,name:node.id,renderer:p.kind,sort_mode:p.sort,material:node.in.material.ref};
        default: throw new Error('No lowering rule for '+op);
    }
    return {fields:e,modules:[...source.modules,op],physicsKeys:op==='physics'?Object.keys(node.in??{}):source.physicsKeys};
}
