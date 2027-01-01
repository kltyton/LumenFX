import {check} from './values.mjs';

// A target owns exactly one route. Keep the event levels independent of the
// incoming JSON order, including when a producer follows all of its consumers.
export function eventChain(emitters) {
    const byName=new Map(emitters.map(e=>[e.name,e]));
    check(byName.size===emitters.length,'ID','emitters','Expected distinct emitter names');
    const depths=new Map(), visiting=new Set(), levels=[[]];
    function visit(e) {
        if(depths.has(e.name))return depths.get(e.name);
        const route=e.gpu_physics?.on_event, path=e.name+'.gpu_physics.on_event';
        check(!visiting.has(e.name),'CYCLE',path,'Recursive emitter route');
        check(visiting.size<=8,'EVENT_DEPTH',path,'At most eight event edges per chain');
        visiting.add(e.name);
        let depth=0;
        if(route?.external===true) {
            // One incoming edge at the asset boundary. The runtime resolves its true
            // depth only after the complete batch of independently authored assets.
            depth=1;
        } else if(route) {
            const parent=byName.get(route.source);
            check(parent,'EVENT_SOURCE',path,'Missing parent emitter');
            depth=1+visit(parent);
            check(depth<=8,'EVENT_DEPTH',path,'At most eight event edges per chain');
        }
        visiting.delete(e.name);
        depths.set(e.name,depth);
        (levels[depth]??=[]).push(e);
        return depth;
    }
    for(const e of emitters)visit(e);
    // Earlier generations must finish consuming the previous step's state
    // before an ancestor can overwrite those slots with new particles.
    const passes=[];
    function batch(depth,phase,accept) {
        const names=levels[depth].filter(e=>accept(e.gpu_physics.on_event.type)).map(e=>e.name);
        if(names.length)passes.push({depth,phase,names});
    }
    if(levels.length===2)batch(1,'all',()=>true);
    else {
        for(let d=levels.length-1;d>=1;d--)batch(d,'retire',type=>type!=='spawn');
        for(let d=1;d<levels.length;d++)batch(d,'spawn',type=>type==='spawn');
    }
    return {levels,depths,passes};
}
