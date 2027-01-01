// Authoring-only trajectory. The optional plane and the 3D scene compete for
// the earliest contact within each motion interval.
import {dot,downward} from './scene.mjs';
const STRIDE=10, MAX_CONTACTS=32, SLEEP_SPEED=.0005;

function move(p,v,a,dt) {
    return {position:p.map((x,i)=>x+dt*(v[i]+.5*dt*a[i])),velocity:v.map((x,i)=>x+dt*a[i])};
}

// No free-flight resimulation during a backwards scrub. Store a packed
// piecewise quadratic rather than one closure per fixed step or bounce.
export function planeTrace(initial,velocity,end,floor,physics,force,variable,budget,scene,born=0) {
    const segments=[], hits=[];
    let p=initial.slice(),v=velocity.slice(),time=0;
    if(floor!==null)p[1]=Math.max(floor,p[1]);
    while(time<end) {
        if(--budget.steps<0||budget.queries<0) {
            budget.truncated=true;
            v=[0,0,0];
            break;
        }
        let dt=variable?Math.min(end-time,1/60):end-time;
        if(scene)dt=scene.step(born+time,dt);
        const a=force(time,p,v,dt).slice();
        // A resting contact supports downward acceleration. A field that changes
        // sign later in the animation can still lift the particle off the plane.
        if(p[1]===floor&&v[1]===0&&a[1]<0)a[1]=0;
        let contact;
        for(let pass=0;scene&&pass<4;pass++) {
            contact=scene.first(p,v,a,dt,physics,born+time,budget);
            if(!contact||contact.t>0)break;
            const {normal,surface=[0,0,0],escape}=contact;
            const approach=dot(v,normal)-dot(surface,normal);
            if(approach< -1e-8)break;
            // Initial penetration and sustained support must not fabricate
            // collision events. Recheck finite supports after at most one tick.
            const inward=Math.min(0,dot(a,normal));
            for(let k=0;k<3;k++) {
                p[k]+=escape*normal[k];
                if(approach<=1e-8)a[k]-=inward*normal[k];
            }
            dt=Math.min(dt,1/60);
            contact=null;
            if(pass===3)budget.truncated=true;
        }
        const ground=floor===null?Infinity:downward(p[1]-floor,v[1],a[1]);
        if(ground<=dt&&(!contact||ground<contact.t))
            contact={t:ground,normal:[0,1,0],surface:[0,0,0],escape:0,collider:'plane'};
        segments.push(time,...p,...v,...a);
        const span=contact?.t??dt;
        ({position:p,velocity:v}=move(p,v,a,span));
        time+=span;
        if(!contact) {
            if(floor!==null)p[1]=Math.max(floor,p[1]);
            continue;
        }
        const {normal,collider,surface=[0,0,0],escape}=contact;
        if(collider==='plane')p[1]=floor;
        else p=p.map((x,k)=>x+escape*normal[k]);
        if(hits.length===MAX_CONTACTS) {
            budget.truncated=true;
            v=[0,0,0];
            break;
        }
        const relative=v.map((x,k)=>x-surface[k]);
        const speed=Math.max(0,-dot(relative,normal)),bounce=speed*(physics.restitution??.35);
        const rest=collider!=='plane'&&normal[1]>.5&&speed<=Math.sqrt(19.62*Math.min(.025,.22*(physics.radius??.08)));
        v=relative.map((x,k)=>surface[k]+(x+speed*normal[k])*(1-(physics.friction??.15))
            +(rest||bounce<SLEEP_SPEED?0:bounce)*normal[k]);
        hits.push({impact:hits.length+1,age:time,speed,position:p.slice(),velocity:v,normal,collider});
    }
    segments.push(time,...p,...v,0,0,0);
    function at(age) {
        let lo=0,hi=segments.length/STRIDE;
        while(hi-lo>1) {
            const m=(lo+hi)>>>1;
            if(segments[m*STRIDE]<=age+1e-12)lo=m;else hi=m;
        }
        const i=lo*STRIDE,t=Math.max(0,age-segments[i]);
        const state=move(segments.slice(i+1,i+4),segments.slice(i+4,i+7),segments.slice(i+7,i+10),t);
        if(floor!==null)state.position[1]=Math.max(floor,state.position[1]);
        return state;
    }
    return {at,hits};
}
