// Shared literal contracts for authoring, compiler diagnostics and JSON Schema.
const number=(minimum,maximum,type='number')=>({type,minimum,maximum});
const vec=(lo,hi)=>({type:'array',minItems:3,maxItems:3,items:number(lo,hi)});
const target=number(0,15,'integer'), temperature=number(-273,10000);
const rows=(maxItems,required,properties)=>({type:'array',minItems:1,maxItems,
    items:{type:'object',additionalProperties:false,required:[required],properties}});
export const tables={
    phases:rows(16,'fraction',{
        fraction:number(0,1),density:number(.1,10),viscosity:number(0,100),tension:number(0,200),
        temperature,heat_capacity:number(.1,100),conductivity:number(0,100),latent_heat:number(0,10000),
        heat_above:temperature,heat_to:target,cool_below:temperature,cool_to:target,tint:vec(0,1)
    }),
    volume_lamps:rows(4,'position',{
        position:vec(-4096,4096),radius:number(0,4096),color:vec(0,1),intensity:number(0,64)
    })
};
function fits(x,spec) {
    if(!spec)return false;
    if(spec.type==='array')return Array.isArray(x)&&x.length===3&&x.every(v=>fits(v,spec.items));
    return Number.isFinite(x)&&x>=spec.minimum&&x<=spec.maximum&&(spec.type!=='integer'||Number.isInteger(x));
}
export function checkTable(type,rows,path,check) {
    const {maxItems,items}=tables[type];
    check(Array.isArray(rows)&&rows.length>=1&&rows.length<=maxItems,'TABLE',path,'Expected 1–'+maxItems+' rows');
    let sum=0;
    for(const [i,row] of rows.entries()) {
        const at=path+'['+i+']';
        check(row&&typeof row==='object'&&!Array.isArray(row)&&Object.hasOwn(row,items.required[0]),
            'TABLE',at,'Missing '+items.required[0]);
        for(const [key,value] of Object.entries(row))
            check(Object.hasOwn(items.properties,key)&&fits(value,items.properties[key]),'TABLE',at+'.'+key,'Unknown or invalid field');
        if(type==='volume_lamps') {
            check(row.radius>0||Math.hypot(...row.position)>=1e-5,'TABLE',at+'.position','Zero direction');
            continue;
        }
        sum+=row.fraction;
        for(const [limit,to] of [['heat_above','heat_to'],['cool_below','cool_to']]) {
            check(Object.hasOwn(row,limit)===Object.hasOwn(row,to)&&
                (!Object.hasOwn(row,to)||(row[to]<rows.length&&row[to]!==i)),
                'PHASE',at+'.'+to,'Provide a threshold and a different, existing target phase');
        }
        check(!(row.cool_below>=row.heat_above),'PHASE',at,'Overlapping temperature thresholds');
    }
    if(type==='phases')check(Math.abs(sum-1)<=1e-5,'PHASE',path,'Fractions must sum to one');
}
