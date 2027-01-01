import {compile} from './compiler.mjs';
import {check, nameOk, record, resourceOk} from './values.mjs';

// Retain the source's render state. A shader substitution must never quietly
// replace a mesh pipeline, animation contract, or a special lighting pass.
const simpleFields=new Set(['fragment_shader','textures','blend','blend_op','depth_test',
    'depth_write','cull','hdr','scene_color','lit','soft_particles']);
const simpleShaders=new Set(['lumenfx:core/effect','lumenfx:core/color']);
const ownRecord=(map,key)=>record(map)&&Object.hasOwn(map,key)&&record(map[key]);

export function bindMaterials(effect,project,slots,options={}) {
    return applyMaterials(effect,compile(project,options).effect?.materials,slots);
}

export function applyMaterials(effect,materials,slots,options={}) {
    check(record(effect)&&[1,2].includes(effect.format_version)&&record(effect.materials)&&
        Array.isArray(effect.emitters)&&effect.emitters.every(record),'EFFECT','effect','Expected a v1 or v2 particle effect');
    check(record(slots)&&Object.keys(slots).length>0,'BIND','slots','Specify at least one target material');
    check(record(materials),'BIND','project','Expected a particle graph with material outputs');
    const result=structuredClone(effect);
    for(const [target,slot] of Object.entries(slots)) {
        const path='slots.'+target;
        check(nameOk(target)&&ownRecord(effect.materials,target),'BIND',path,'Unknown effect material');
        check(record(slot)&&Object.keys(slot).every(k=>k==='from'||k==='textures')&&
            nameOk(slot.from)&&ownRecord(materials,slot.from),'BIND',path,'Specify a graph material in from');
        const graph=materials[slot.from],base=effect.materials[target];
        check(typeof graph.custom_glsl==='string','BIND',path+'.from','Expected an authored fragment graph');
        const consumers=effect.emitters.filter(e=>e.material===target);
        check(consumers.length>0&&consumers.every(e=>['sprite','ribbon'].includes(e.renderer)),
            'BIND',path,'Material must be used exclusively by sprites or ribbons');
        const unsupported=Object.keys(base).find(k=>!simpleFields.has(k));
        check(!unsupported&&simpleShaders.has(base.fragment_shader)&&(!base.lit||options.litMaterials?.has(graph)===true)&&!base.soft_particles,
            'STATE',path,'Expected a plain color or textured material, check '+(unsupported||'shader and lighting'));
        check(base.blend===graph.blend&&(!base.scene_color||graph.scene_color)&&
            !(graph.scene_color&&base.depth_write),'STATE',path,'Incompatible blend, scene input or depth write');
        const textures={...graph.textures};
        const mapping=slot.textures===undefined?{}:slot.textures;
        check(record(mapping),'TEXTURE',path+'.textures','Expected graph sampler to effect sampler mapping');
        for(const [dst,src] of Object.entries(mapping)) {
            check(Object.hasOwn(textures,dst)&&typeof src==='string'&&/^Sampler([0-9]|1[0-5])$/.test(src)&&
                record(base.textures)&&Object.hasOwn(base.textures,src)&&resourceOk(base.textures[src])&&
                base.textures[src].endsWith('.png'),'TEXTURE',path+'.textures.'+dst,'Unknown sampler or invalid source PNG');
            textures[dst]=base.textures[src];
        }
        const material={...structuredClone(graph),textures,hdr:!!(base.hdr||graph.hdr)};
        for(const k of ['blend_op','depth_test','depth_write','cull'])if(Object.hasOwn(base,k))material[k]=base[k];
        result.materials[target]=material;
    }
    return result;
}
