import {tables} from './medium-tables.mjs';
import {materialSlots} from './material-nodes.mjs';
import {registry,referenceTypes} from './registry.mjs';
const id = {type:'string',pattern:'^[a-zA-Z][a-zA-Z0-9_]{0,63}$'};
const tuple = size => ({type:'array', minItems:size,maxItems:size,items:{type:'number'}});
const object = (properties,required=[])=>({type:'object',properties,required,additionalProperties:false});
const ref=object({ref:id,port:id},['ref']);
const param=object({param:id},['param']);

function input(port) {
    const {type,options,min,max,value}=port;
    if(referenceTypes.includes(type)) return ref;
    let schema;
    switch(type) {
        case 'phases': case 'volume_lamps': return {...tables[type],default:value};
        case 'samples': return {type:'array',minItems:1,maxItems:65536,items:{type:'number',minimum:-1e12,maximum:1e12},default:value};
        case 'curve': case 'gradient': {
            const time={type:'number',minimum:0,maximum:1};
            const number={type:'number'};
            const key=type==='gradient'?object({time,color:tuple(4)},['time','color'])
                :object({time,value:number,interpolation:{enum:['linear','constant','cubic']},arrive:number,leave:number},['time','value']);
            schema={type:'array',items:key,minItems:1,maxItems:256};
            break;
        }
        case 'fragment2': case 'fragment3': case 'fragment4': schema=tuple(Number(type.at(-1))); break;
        case 'vec3': case 'rgba': case 'color': case 'quat': case 'matrix':
            schema=tuple(type==='vec3'?3:type==='matrix'?16:4); break;
        case 'texture': schema={type:'string',pattern:'^[a-z0-9_.-]+:[a-z0-9_./-]+[.]png$'}; break;
        case 'samplers': return {...object(Object.fromEntries(materialSlots.slice(1).map(slot=>
            [slot,input({type:'texture'}).oneOf[0]]))),default:value};
        case 'resource': schema={type:'string',pattern:'^[a-z0-9_.-]+:[a-z0-9_./-]+$'}; break;
        case 'formula': return {type:'string',minLength:1,maxLength:512,default:value};
        case 'enum': schema={enum:options}; break;
        case 'boolean': schema={type}; break;
        default: return {oneOf:[{type:type==='integer'?'integer':'number',minimum:min,maximum:max},ref,param],default:value};
    }
    return {oneOf:[schema,ref],default:value};
}

export function schema() {
    const alternatives=Object.entries(registry).map(([op,{ports}])=>{
        if(op==='subgraph')return object({id,op:{const:op},module:id,at:tuple(2),
            in:{type:'object',properties:{},additionalProperties:{oneOf:[ref,param,{type:'number'}]}}},['id','op','module']);
        const inputs=object(Object.fromEntries(Object.entries(ports).map(([k,p])=>[k,input(p)])),
            Object.keys(ports).filter(k=>ports[k].value===undefined));
        return object({id,op:{const:op},in:inputs,at:tuple(2)},inputs.required.length?['id','op','in']:['id','op']);
    });
    const num={type:'number'};
    const parameters={type:'object',propertyNames:id,additionalProperties:object({group:{type:'string'},default:num,min:num,max:num},['default'])};
    const types=[...new Set(Object.values(registry).filter(s=>!s.dynamic).map(s=>s.output))];
    const members=alternatives.flatMap((variant,i)=>{
        const spec=registry[variant.properties.op.const];
        return spec.output==='output'?[]:[{$ref:'#/properties/nodes/items/oneOf/'+i}];
    });
    const definition=object({version:{const:1},kind:{const:'module'},output:id,parameters,
        exports:{type:'array',maxItems:15,uniqueItems:true,items:id},
        forwards:{type:'object',maxProperties:15,propertyNames:id,additionalProperties:object({ref:id,port:id},['ref','port'])},
        inputs:{type:'object',propertyNames:id,additionalProperties:{enum:types}},
        nodes:{type:'array',minItems:1,maxItems:2048,items:{oneOf:members}}},
        ['version','kind','output','parameters','inputs','nodes']);
    return {$schema:'https://json-schema.org/draft/2020-12/schema',title:'LumenFX external graph v1',
        ...object({version:{const:1},id:{type:'string',pattern:'^[a-z0-9_.-]+:[a-z0-9_./-]+$'},
        parameters,modules:{type:'object',maxProperties:128,propertyNames:id,additionalProperties:definition},
        budget:{type:'object',propertyNames:{enum:['particles','emitters','lights','stateBytes','groups']},additionalProperties:{type:'integer',minimum:0}},
        nodes:{type:'array',minItems:1,maxItems:2048,items:{oneOf:alternatives}}},['version','id','nodes'])};
}
