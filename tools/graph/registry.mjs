import {materialNodes} from './material-nodes.mjs';
// Authoring metadata is shared by the editor, CLI, compiler and external clients.
// A port with a default accepts a literal or a connection. A bare type is required.
const t = (type, value, min, max) => ({ type, value, min, max });
const n = (v, min, max) => t('number', v, min, max);
const s = v => t('scalar', v);
const v3 = v => t('vec3', v);
const choice = (value, ...options) => ({type: 'enum', value, options: [value, ...options]});
// Omission asks the loader to select GPU_REQUIRED for physics and AUTO otherwise.
const simulationPolicy=()=>choice('default','auto','gpu_preferred','gpu_required','cpu_compatible');
const node = (stage, output, ports) => ({stage, output, ports});
const formula = type => ({formula:t('formula','a'),a:t(type,0),b:t(type,0),c:t(type,0),d:t(type,0)});
const ramp=()=>t('curve',[{time:0,value:1},{time:1,value:1}]);
export const mediumPorts={
    resolution:t('integer',0,0,128),spacing:n(.1,.005,8),iso:n(.35,.001,64),
    extinction:n(3,.01,100),anisotropy:n(.2,-.9,.9),phase_fraction:n(0,0,1),
    density_ratio:n(1,.1,10),tension:n(0,0,200),buoyancy:n(0,-100,100),
    interaction_group:t('integer',0,0,65535),open_faces:t('integer',0,0,63),
    orient_grid:t('boolean',false),external_feed:t('boolean',false),
    shadow_steps:t('integer',5,0,32),scatter_steps:t('integer',0,0,8),scatter_orders:t('integer',1,1,4),
    history:n(0,0,.98),edge_sensitivity:n(0,0,128),
    surface_steps:t('integer',0,0,32),vorticity:n(0,0,100),
    cloth_surface:t('boolean',false),tear_ratio:n(0,0,100)
};
export const referenceTypes=['emitter','material','output','field','volume_field','events','points','profile','grading','clock'];

export const stages = ['value','system_spawn','system_update','emitter_spawn','emitter_update','particle_spawn',
    'particle_initialize','particle_update','simulation_stage','collision','constraint','event','particle_death','render','post_process'];
export function operationStage(n) {
    return (n.op==='on_event'||n.op==='on_port')&&n.in?.type==='death'?'particle_death':registry[n.op].stage;
}
export const registry = {
    // Source-only call site. The module supplies its ports and result type.
    subgraph: {stage:'inline',output:'dynamic',ports:{},dynamic:true},
    sample_texture: node('value','rgba',{width:t('integer',1,1,1024),height:t('integer',1,1,1024),
        pixels:t('samples',[1,1,1,1]),u:n(.5,0,1),v:n(.5,0,1),filter:choice('linear','nearest')}),
    sample_sdf: node('value','number',{size:v3([1,1,1]),origin:v3([0,0,0]),step:v3([1,1,1]),
        distances:t('samples',[0]),point:v3([0,0,0])}),
    sample_mesh: node('value','points',{vertices:t('samples',[0,0,0,1,0,0,0,1,0]),indices:t('samples',[0,1,2]),
        count:t('integer',24,1,64),seed:t('integer',1,0,4294967295)}),
    sample_bone: node('value','vec3',{palette:t('samples',[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]),
        joint:t('integer',0,0,4095),point:v3([0,0,0])}),
    sample_block: node('value','number',{size:v3([1,1,1]),origin:v3([0,0,0]),point:v3([0,0,0]),
        palette_indices:t('samples',[0])}),
    sample_entity: node('value','vec3',{positions:t('samples',[0,0,0]),point:v3([0,0,0]),radius:n(16,0,4096)}),
    sample_environment: node('value','number',{size:v3([1,1,1]),origin:v3([0,0,0]),point:v3([0,0,0]),
        weather_light:t('samples',[0,0,1,0]),channel:choice('rain','thunder','sky','block')}),
    point_at: node('value','vec3',{points:t('points'),index:t('integer',0,0,63)}),
    component: node('value','number',{vector:v3([0,0,0]),axis:choice('x','y','z')}),
    seeded_random: node('value','number',{seed:t('integer',1,0,4294967295),min:n(0),max:n(1)}),
    number: node('value', 'number', {value: n(1)}),
    vector: node('value', 'vec3', {x:n(0), y:n(1), z:n(0)}),
    rgba: node('value', 'rgba', {r:n(1), g:n(1), b:n(1), a:n(1,0,1)}),
    scale: node('value', 'vec3', {vector:v3([0,1,0]), factor:n(1)}),
    cross: node('value', 'vec3', {a:v3([1,0,0]), b:v3([0,1,0])}),
    dot: node('value', 'number', {a:v3([1,0,0]), b:v3([0,1,0])}),
    rotate: node('value', 'vec3', {vector:v3([0,1,0]), quaternion:t('quat',[0,0,0,1])}),
    axis_angle: node('value','quat',{axis:v3([0,1,0]),degrees:n(45,-360000,360000)}),
    compose_rotation: node('value','quat',{first:t('quat',[0,0,0,1]),then:t('quat',[0,0,0,1])}),
    slerp: node('value','quat',{a:t('quat',[0,0,0,1]),b:t('quat',[0,1,0,0]),factor:n(.5,0,1)}),
    trs: node('value','matrix',{translation:v3([0,0,0]),rotation:t('quat',[0,0,0,1]),scale:v3([1,1,1])}),
    transform: node('value', 'vec3', {point:v3([0,0,0]), matrix:t('matrix',[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1])}),
    add: node('value', 'scalar', {a:s(0), b:s(1)}),
    multiply: node('value', 'scalar', {a:s(1), b:s(1)}),
    range: node('value', 'scalar', {min:n(0), max:n(1)}),
    age: node('value', 'scalar', {}),
    curve: node('value', 'scalar', {keys:t('curve', [{time:0,value:1},{time:1,value:0}])}),
    gradient: node('value', 'color', {stops:t('gradient', [{time:0,color:[1,1,1,1]},{time:1,color:[1,0.4,0,0]}])}),
    curve_keys: node('value','curve',{keys:t('curve',[{time:0,value:0},{time:.5,value:1},{time:1,value:0}])}),
    gradient_stops: node('value','gradient',{stops:t('gradient',[{time:0,color:[1,.6,.3,1]},{time:1,color:[.2,.4,1,0]}])}),
    blend_curves: node('value','curve',{a:ramp(),b:t('curve',[{time:0,value:0},{time:1,value:1}]),
        factor:n(.5,0,1),samples:t('integer',64,2,255)}),
    blend_gradients: node('value','gradient',{a:t('gradient',[{time:0,color:[1,1,1,1]}]),
        b:t('gradient',[{time:0,color:[0,0,0,1]}]),factor:n(.5,0,1)}),
    sample_curve: node('value','number',{keys:ramp(),time:n(.5,0,1)}),
    sample_gradient: node('value','rgba',{stops:t('gradient',[{time:0,color:[1,.3,0,1]},{time:1,color:[0,.5,1,1]}]),time:n(.5,0,1)}),
    remap_curve: node('value','scalar',{keys:ramp(),clock:t('curve',[{time:0,value:0},{time:1,value:1}]),samples:t('integer',64,2,255)}),
    oscillator: node('value','scalar',{wave:choice('sine','triangle','pulse'),cycles:t('integer',2,1,16),
        phase:n(0,0,1),bias:n(1),amplitude:n(.5),samples:t('integer',64,4,255)}),
    event_keys: node('value','events',{keys:t('samples',[0,1,1])}),
    timer: node('value','events',{start:n(0,0),interval:n(.25,.001),repeat:t('integer',4,1,256),
        count:t('integer',10,1,65536),envelope:ramp(),probability:n(1,0,1)}),
    combine_events: node('value','events',{a:t('events'),b:t('events')}),
    remap_events: node('value','events',{events:t('events'),speed:n(1,.001,1000),offset:n(0),chance:n(1,0,1)}),
    event_window: node('value','events',{events:t('events'),start:n(0,0),end:n(2,0),stride:t('integer',1,1,256),rebase:t('boolean',false)}),
    jitter_events: node('value','events',{events:t('events'),seed:t('integer',1,0,4294967295),seconds:n(.025,0),amount:n(.15,0,1)}),
    curve_events: node('value','events',{keys:t('curve',[{time:0,value:0},{time:.5,value:1},{time:1,value:0}]),
        level:n(.5),edge:choice('rising','falling','both'),seconds:n(2,.001),count:t('integer',8,1,65536),samples:t('integer',128,2,256)}),
    distribute: node('value','points',{kind:choice('spiral','ring','sphere','line'),count:t('integer',24,1,64),
        position:v3([0,1,0]),extent:v3([1,1,1]),turns:n(2,-32,32),phase:n(0,0,1),radius:ramp()}),
    transform_points: node('value','points',{points:t('points'),matrix:t('matrix',[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1])}),
    path_points: node('value','points',{vertices:t('samples',[-1,0,0,0,2,0,1,0,0]),closed:t('boolean',false),count:t('integer',24,1,64)}),
    scatter_points: node('value','points',{points:t('points'),seed:t('integer',1,0,4294967295),radius:v3([.1,.1,.1])}),
    splat_cloud: node('render','output',{points:t('points'),scale:v3([.09,.09,.09]),size:ramp(),
        tint:t('color',[.25,.8,1,.9]),rotation:t('quat',[0,0,0,1])}),
    system_clock: node('system_spawn','clock',{duration:n(4,.001),delay:n(0,0),loop:t('boolean',true)}),
    system_envelope: node('system_update','clock',{clock:t('clock'),multiplier:s(1)}),
    clocked_emitter: node('emitter_spawn','emitter',{clock:t('clock'),rate:s(30),capacity:t('integer',128,1,1000000),
        local:t('boolean',false),simulation_policy:simulationPolicy()}),
    distance_emit: node('emitter_update','emitter',{source:t('emitter'),distance_spacing:n(.1,.0001),movement_threshold:n(8,.0001)}),
    emitter: node('emitter_spawn', 'emitter', {
        rate:s(30), capacity:t('integer',128,1,1000000), duration:n(4,0.001), delay:n(0,0),
        loop:t('boolean',true), local:t('boolean',false),simulation_policy:simulationPolicy()
    }),
    burst: node('particle_spawn', 'emitter', {source:t('emitter'), time:n(0,0), count:t('integer',10,1,65536), probability:n(1,0,1)}),
    trigger: node('particle_spawn','emitter',{source:t('emitter'),events:t('events')}),
    shape: node('particle_spawn', 'emitter', {source:t('emitter'), kind:choice('sphere','point','box','cone','cylinder','circle','hemisphere','edge','box_edge'), size:v3([0.1,0.1,0.1]), surface:t('boolean',false), angle:n(0,0,1.57079)}),
    initialize: node('particle_initialize', 'emitter', {
        source:t('emitter'), lifetime:s(1.5), speed:s(1), direction:v3([0,1,0]), width:s(.1), height:s(.1),
        rotation:s(0), mass:s(1), tint:t('color',[1,1,1,1])
    }),
    force: node('particle_update', 'emitter', {source:t('emitter'), acceleration:v3([0,-1,0])}),
    motion: node('particle_update', 'emitter', {source:t('emitter'), drag:s(.1), spin:s(0), x:s(0), y:s(0), z:s(0)}),
    field_source: node('particle_update','field',{
        kind:choice('vortex','radial','directional','sink','shock_front'), position:v3([0,0,0]),
        axis:v3([0,1,0]), radius:n(2,.001,4096), strength:n(1,-4096,4096), falloff:n(1,0,16)
    }),
    field_mix: node('particle_update','field',{a:t('field'), b:t('field'), factor:n(1,-64,64)}),
    field_grid: node('particle_update','volume_field',{
        field:t('field'), min:v3([-2,-2,-2]), max:v3([2,2,2]),
        width:t('integer',16,1,128), height:t('integer',16,1,128), depth:t('integer',16,1,128)
    }),
    sample_field: node('particle_update','emitter',{
        source:t('emitter'), grid:t('volume_field'), strength:v3([1,1,1]), frequency:n(1,.001,1024),
        scroll:v3([0,0,0]), tile_x:t('boolean',false), tile_y:t('boolean',false), tile_z:t('boolean',false),
        scale_lookup_by_owner:t('boolean',false)
    }),
    noise: node('particle_update', 'emitter', {source:t('emitter'), strength:v3([.1,.1,.1]), frequency:n(1,.001), scroll:v3([0,1,0])}),
    animate: node('particle_update', 'emitter', {source:t('emitter'), size:s(1), color:t('color',[1,1,1,1])}),
    flipbook: node('particle_update','emitter',{source:t('emitter'),columns:t('integer',4,1,65535),
        rows:t('integer',4,1,65535),row:t('integer',-1,-1,65534),frame:s(0)}),
    custom: node('particle_update', 'emitter', {source:t('emitter'), x:s(0), y:s(0), z:s(0), w:s(0)}),
    physics: node('particle_update', 'emitter', {
        source:t('emitter'), solver:choice('boids','contact','liquid','granular','rope','cloth','ballistic','soft_body','shallow_water','smoke','fire'),
        radius:n(.08,.001,2), range:n(.4,.002,16), strength:n(2,0,200), damping:n(.2,0,20), cohesion:n(.5,0,100),
        alignment:n(.5,0,100), max_speed:n(8,.01,256), restitution:n(.35,0,1), friction:n(.15,0,1),
        iterations:t('integer',2,1,8), neighbors:t('integer',24,1,64), columns:t('integer',8,1,256),
        compliance:n(.0001,0,1), world_radius:t('integer',0,0,4), attraction:n(0,-256,256), vortex:n(0,-256,256),
        wind:v3([0,0,0]), rest_density:n(4,1,64), entity_collisions:t('boolean',false),
        environment:n(0,0,1), wave_drive:n(0,0,20),
        bend:n(0,0,1), volume:n(0,0,1), pin_end:t('boolean',false), self_collision:t('boolean',false),
        ...mediumPorts
    }),
    phase_table: node('simulation_stage','emitter',{source:t('emitter'),
        phases:t('phases',[{fraction:1,temperature:80,heat_above:100,heat_to:1},{fraction:0,density:.5}]),
        inlet_phase:t('integer',-1,-1,15),ambient_temperature:n(20,-273,10000),heat_exchange:n(0,0,100)}),
    volume_lights: node('simulation_stage','emitter',{source:t('emitter'),
        lights:t('volume_lamps',[{position:[.5,1,.2],color:[1,.88,.7],intensity:1}])}),
    vaporize: node('simulation_stage','emitter',{source:t('emitter'),grid:t('output'),
        phase:t('integer',1,0,15),density:n(.2,.001,4),condense_phase:t('integer',-1,-1,15),
        below:n(65,0,800),reserve:n(0,0,3.9999998)}),
    world_contacts: node('collision','emitter',{source:t('emitter'),world_radius:t('integer',1,1,4),
        entity_collisions:t('boolean',false),restitution:n(.35,0,1),friction:n(.15,0,1)}),
    lattice_constraints: node('constraint','emitter',{source:t('emitter'),iterations:t('integer',2,1,8),
        compliance:n(.0001,0,1),bend:n(0,0,1),volume:n(0,0,1),pin_end:t('boolean',false),self_collision:t('boolean',false)}),
    on_port: node('event','emitter',{
        source:t('emitter'), port:t('resource','host:impact'), type:choice('collision','spawn','death'),
        limit:t('integer',64,1,256), inherit_velocity:n(0,-4,4), min_speed:n(0,0,256)
    }),
    on_event: node('event','emitter',{
        source:t('emitter'), parent:t('output'), type:choice('collision','spawn','death'),
        limit:t('integer',64,1,256), inherit_velocity:n(0,-4,4), min_speed:n(0,0,256)
    }),
    ...materialNodes,
    channel: node('render','fragment',{slot:choice('time','u','v','red','green','blue','alpha','particle_x','particle_y','particle_z','particle_w','custom_x','custom_y','custom_z','custom_w','world_x','world_y','world_z','texture_r','texture_g','texture_b','texture_a')}),
    read: node('simulation_stage','compute',{slot:choice('x','y','z','w','index','count','time','delta','seed',
        'cell_x','cell_y','cell_z','width','height','depth'),offset:t('integer',0,-16,16)}),
    grid_read: node('simulation_stage','compute',{slot:choice('x','y','z','w'),
        dx:t('integer',0,-16,16),dy:t('integer',0,-16,16),dz:t('integer',0,-16,16),
        edge:choice('clamp','wrap','zero','mirror')}),
    compute: node('simulation_stage','compute',formula('compute')),
    kernel: node('simulation_stage','output',{count:t('integer',128,1,65536),steps:t('integer',1,1,8),
        rows:t('integer',1,1,65536),layers:t('integer',1,1,65536),
        x:t('compute',0),y:t('compute',0),z:t('compute',0),w:t('compute',0)}),
    formula: node('render','fragment',formula('fragment')),
    expression: node('render','fragment',{a:t('fragment',1),b:t('fragment',0),op:choice('multiply','add','subtract','min','max','sin','cos','fract','abs','saturate','pulse','divide','length','sqrt','step','smooth','sign','floor','ceil')}),
    material: node('render', 'material', {
        blend:choice('additive','alpha','premultiplied','soft_additive'), texture:t('texture','lumenfx:textures/misc/white.png'),
        samplers:t('samplers',{}),
        gain:n(1,.001,1000), hdr:t('boolean',false), depth_write:t('boolean',false), mask:choice('disc','ring','texture'), softness:n(.4,.001,1),
        pulse:n(0,0,100), ring:n(.65,.001,1), emission:t('fragment',1), alpha:t('fragment',1),
        red:t('fragment',1),green:t('fragment',1),blue:t('fragment',1),
        base:t('fragment4',[1,1,1,1]),base_mode:choice('multiply','replace_texture','replace')
    }),
    render: node('render', 'output', {source:t('emitter'), material:t('material'), kind:choice('sprite','ribbon','beam'), sort:choice('distance','none','view_depth')}),
    surface_base: node('render','profile',{
        preset:choice('native_labpbr','forged_metal','painted_metal','slime','rubber','stone','wood','cloth','leather',
            'skin','glass','iron','copper','gold','aluminum','chrome','fur','scales','bone','oxidized_copper',
            'foliage','velvet','waxed_canvas','glazed_ceramic'),
        native_labpbr:t('boolean',true),normal_filter:choice('linear','nearest'),shape_normal_lighting:t('boolean',false),
        static_sheen_scale:n(1,0,2),height_scale:n(1,0,1),normal_compensation:n(1.15,.1,3)
    }),
    surface_map: node('render','profile',{source:t('profile'),
        slot:choice('normal','specular','albedo_override','connected_normal','flow_map','surface_zones'),texture:t('texture')}),
    surface_merge: node('render','profile',{source:t('profile'),scope:choice('bone_chain','same_bone','all_connected'),
        continuous_droplets_and_weave:t('boolean',true),smooth_connected_normals:t('boolean',true),
        respect_material_zones:t('boolean',true),merge_tolerance:n(.35,.05,4),max_angle_degrees:n(45,5,120),
        surface_curvature:n(.32,0,.95),world_surface_scale:n(1,.25,4)}),
    surface_wet: node('render','profile',{source:t('profile'),max_darkening:n(.42,0,.85),saturation_boost:n(.18,0,.6),
        wet_smoothness_target:n(.94,0,.99),wet_f0:n(.024,0,.2),entity_space_pattern:t('boolean',false),
        body_projected_water:t('boolean',false),droplet_scale:n(14,1,256),droplet_strength:n(.95,0,2.5),
        droplet_speed:n(.55,0,4),micro_droplet_scale:n(34,2,512),streak_strength:n(.78,0,2),
        stain_contrast:n(.55,0,1),droplet_refraction_darken:n(.14,0,.45)}),
    entity_surface: node('render','output',{source:t('profile'),entity:t('resource','minecraft:iron_golem'),
        priority:t('integer',0,-2147483648,2147483647),resolution:t('integer',512,64,2048),crisp_pixel_albedo:t('boolean',true)}),
    grade: node('post_process','grading',{enabled:t('boolean',true),gamma:v3([1,1,1]),master:n(1,.01,16)}),
    optics: node('post_process','grading',{source:t('grading'),vignette:n(.4,0,1),fringe:n(0,0,32)}),
    film_grain: node('post_process','grading',{source:t('grading'),intensity:n(.25,0,2),texel:n(1,1,16)}),
    post_process: node('post_process','output',{source:t('grading'),weight:n(1,0,1),priority:n(0,-1e5,1e5)}),
    light: node('render', 'output', {position:v3([0,1,0]), color:v3([1,.7,.2]), radius:n(3,.25,128), intensity:n(1,.05,1000)}),
    volume: node('render','output',{position:v3([0,0,0]),color:v3([.5,.7,1]),size:v3([1,1,1]),density:n(.6,0,2)}),
    decal: node('render','output',{position:v3([0,0,0]),color:t('rgba',[1,1,1,.8]),size:v3([1,1,1])}),
    splat: node('render','output',{position:v3([0,0,0]),color:t('rgba',[1,1,1,.8]),scale:v3([.35,.35,.35]),rotation:t('quat',[0,0,0,1])})
};

export const compatible = (out, into) => out === into || (out === 'number' && ['scalar','fragment','compute'].includes(into)) || (out === 'rgba' && ['color','fragment4'].includes(into)) || (out === 'vec3' && into === 'fragment3');
export const defaults = {particles:65536, emitters:128, lights:32, stateBytes:4194304, groups:2048};

// These are entry points into one type system. A single asset can span several
// domains, e.g. particles, events, forces and material expressions.
const family=(label,example,output,ops)=>({label,example,output,ops:ops.split(' ')});
export const families={
    particle_simulation:family('粒子模拟','duet','effect','system_clock system_envelope clocked_emitter emitter distance_emit burst trigger shape initialize motion force animate custom render'),
    material:family('材质','iris','effect','channel expression formula material sample_texture '+Object.keys(materialNodes).join(' ')),
    compute:family('计算','wave','host_kernel','read grid_read compute kernel'),
    physics:family('物理','loom','effect','physics phase_table vaporize world_contacts lattice_constraints sample_entity sample_block sample_environment'),
    force_field:family('力场','whorl','effect','field_source field_mix field_grid sample_field force noise'),
    volume:family('体积','smoke','effect','volume physics volume_lights vaporize'),
    post_process:family('后处理','dusk','host_component','grade optics film_grain post_process'),
    surface:family('实体表面','bronze','surface','surface_base surface_merge surface_wet surface_map entity_surface'),
    event:family('事件','impact','effect','timer event_keys combine_events remap_events event_window jitter_events curve_events trigger on_event on_port'),
    animation:family('动画','chime','effect','curve gradient curve_keys gradient_stops blend_curves blend_gradients sample_curve sample_gradient remap_curve oscillator animate flipbook system_envelope sample_bone axis_angle compose_rotation slerp trs'),
    procedural_generation:family('程序生成','helix','effect','distribute path_points scatter_points transform_points splat_cloud splat sample_mesh sample_sdf point_at seeded_random')
};

export function capabilities() {
    const blocks=stages.slice(1).map(stage=>({
        stage,
        ops:Object.keys(registry).filter(op=>registry[op].stage===stage||stage==='particle_death'&&(op==='on_event'||op==='on_port')),
        ...(stage==='particle_death'?{when:'on_event.type == death'}:{}),
        ...(stage==='event'?{when:'on_event.type == collision or spawn'}:{})
    }));
    return {version:1,families,stages:blocks};
}
