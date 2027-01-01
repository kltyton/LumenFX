// External inspection only. Boxes use the two vec4 records of JsonPhysicsBatch.
// The indexed proxy uses the local coordinates and pose pair of SweptMesh.of.
const ZERO=[0,0,0], EPS=1e-8;
export const dot=(a,b)=>a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
const sub=(a,b)=>[a[0]-b[0],a[1]-b[1],a[2]-b[2]];
const add=(a,b,t)=>[a[0]+t*b[0],a[1]+t*b[1],a[2]+t*b[2]];
const norm=v=>Math.hypot(...v);
const cross=(a,b)=>[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]];
const clamp=t=>Math.max(0,Math.min(1,t));
const triplet=(a,i)=>a.slice(i*3,i*3+3);
const vector=(a,n,max)=>Array.isArray(a)&&a.length===n&&a.every(x=>Number.isFinite(x)&&Math.abs(x)<=max);
const object=(o,keys)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.keys(o).every(k=>keys.includes(k));
function requireScene(ok,message) {
    if(!ok)throw new RangeError('scene: '+message);
}

// First descending root of the signed distance along a constant acceleration.
export function downward(gap,velocity,acceleration) {
    if(gap===0&&velocity<0)return 0;
    if(acceleration===0)return velocity<0?-gap/velocity:Infinity;
    const square=velocity*velocity-2*acceleration*gap;
    if(square<=0)return Infinity;
    const speed=Math.sqrt(square);
    const t=velocity<0?2*gap/(speed-velocity):(-velocity-speed)/acceleration;
    return t>=0?t:Infinity;
}

function boxTime(box,p,v,a,dt,r) {
    let inside=true,depth=Infinity,best;
    for(let i=0;i<3;i++)for(const sign of [-1,1]) {
        const face=(sign===1?box.hi[i]:box.lo[i])+sign*r;
        const gap=sign*(p[i]-face);
        if(gap< -EPS) {
            if(!best?.normal&&-gap<depth) {depth=-gap;best={axis:i,sign};}
            continue;
        }
        inside=false;
        const speed=v[i]*sign,accel=a[i]*sign;
        const support=gap<EPS&&Math.abs(speed)<EPS&&accel<0;
        const t=support?0:downward(Math.max(0,gap),speed,accel);
        if(t>dt)continue;
        let outside=false;
        for(let j=0;j<3;j++)if(j!==i) {
            const u=p[j]+t*(v[j]+.5*t*a[j]);
            if(u<box.lo[j]-r-EPS||u>box.hi[j]+r+EPS)outside=true;
        }
        if(!outside&&(!best?.normal||best.t>t)) {
            const normal=[0,0,0];normal[i]=sign;
            best={normal,t,escape:Math.max(0,-gap)};
        }
    }
    if(inside) {
        const normal=[0,0,0];normal[best.axis]=best.sign;
        return {normal,t:0,escape:depth};
    }
    return best?.normal?best:null;
}

// Find the closest witness, including edge and vertex regions. A collapsed
// face is still a set of line segments and never divides by its zero area.
function witness(p,tri) {
    const [a,b,c]=tri,ab=sub(b,a),ac=sub(c,a),ap=sub(p,a);
    const u=dot(ab,ab),v=dot(ab,ac),w=dot(ac,ac),det=u*w-v*v;
    if(det>1e-18) {
        const s=(w*dot(ap,ab)-v*dot(ap,ac))/det,t=(u*dot(ap,ac)-v*dot(ap,ab))/det;
        if(s>=0&&t>=0&&s+t<=1)return {point:add(add(a,ab,s),ac,t),weights:[1-s-t,s,t]};
    }
    let best;
    for(let i=0;i<3;i++) {
        const j=(i+1)%3,edge=sub(tri[j],tri[i]);
        const s=clamp(dot(sub(p,tri[i]),edge)/(dot(edge,edge)||1));
        const point=add(tri[i],edge,s),distance=norm(sub(p,point));
        if(!best||distance<best.distance) {
            const weights=[0,0,0];weights[i]=1-s;weights[j]=s;
            best={point,distance,weights};
        }
    }
    return best;
}

// Isolate roots on monotone intervals. The squared distance to a fixed line
// has degree four for an accelerated particle. Include both segment caps.
function roots(coefficients,end) {
    const c=coefficients;
    while(c.length>1&&c.at(-1)===0)c.pop();
    if(c.length<2)return [];
    if(c.length===2) {
        const t=-c[0]/c[1];
        return t>=0&&t<=end?[t]:[];
    }
    const points=[0,...roots(c.slice(1).map((x,i)=>x*(i+1)),end),end];
    const f=t=>c.reduceRight((sum,x)=>sum*t+x,0),out=[];
    for(let i=1;i<points.length;i++) {
        let lo=points[i-1],hi=points[i];
        const left=f(lo),right=f(hi);
        if(left===0)out.push(lo);
        if(left*right<0) {
            for(let j=0;j<38;j++) {
                const mid=(lo+hi)*.5;
                if(f(mid)*left>0)lo=mid;else hi=mid;
            }
            out.push((lo+hi)*.5);
        }
        if(right===0&&i===points.length-1)out.push(hi);
    }
    return out;
}

function rigidTime(points,surface,p,velocity,a,dt,r) {
    const v=sub(velocity,surface),u=sub(points[1],points[0]),w=sub(points[2],points[0]);
    const axis=cross(u,w),len=norm(axis),n=len>EPS?axis.map(x=>x/len):null;
    let best;
    function consider(t) {
        if(!(t>=0&&t<=dt)||best&&t>=best.t)return;
        const x=add(add(p,v,t),a,.5*t*t),delta=sub(x,witness(x,points).point),d=norm(delta);
        if(d>r+EPS)return;
        const normal=d>EPS?delta.map(y=>y/d):n?.map(y=>dot(n,v)>0?-y:y);
        if(!normal)return;
        const vn=dot(normal,add(v,a,t));
        if(d>=r-EPS&&(vn>EPS||vn>=-EPS&&(t>0||dot(normal,a)>=-EPS)))return;
        best={normal,t,escape:Math.max(0,r-d),surface};
    }
    consider(0);
    if(best)return best;
    if(n) {
        const dist=dot(n,sub(p,points[0])),vn=dot(v,n),an=dot(a,n);
        for(const sign of [-1,1]) {
            const gap=sign*dist-r;
            if(gap>=-EPS)consider(downward(Math.max(0,gap),sign*vn,sign*an));
        }
        // A sphere cannot touch a feature while outside the face slab.
        const d=t=>dist+t*(vn+.5*t*an);
        const turn=an?dt*clamp(-vn/(an*dt)):0;
        if(Math.min(dist,d(dt),d(turn))>r+EPS||Math.max(dist,d(dt),d(turn))< -r-EPS)return best;
    }
    for(let i=0;i<3;i++) {
        const p0=points[i],edge=sub(points[(i+1)%3],p0),length=dot(edge,edge);
        // For short steps far from an edge, the distance to its segment
        // cannot close by more than this interval's travel bound.
        const offset=sub(p,p0),closest=add(offset,edge,-clamp(dot(offset,edge)/(length||1)));
        if(norm(closest)>r+dt*(norm(v)+.5*dt*norm(a))+EPS)continue;
        for(const line of [false,true]) {
            if(line&&!length)continue;
            const project=x=>line?add(x,edge,-dot(edge,x)/length):x;
            const d0=project(offset),d1=project(v),d2=project(a).map(x=>x*.5);
            const c=[dot(d0,d0)-r*r,2*dot(d0,d1),dot(d1,d1)+2*dot(d0,d2),2*dot(d1,d2),dot(d2,d2)];
            for(const t of roots(c,best?.t??dt))consider(t);
        }
    }
    return best;
}

function meshTime(face,p,v,a,dt,r,clock,budget) {
    const {points,velocities}=face.at(clock);
    if(velocities.every(u=>norm(sub(u,velocities[0]))<1e-10))
        return rigidTime(points,velocities[0],p,v,a,dt,r);
    // Distance cannot close faster than the largest relative speed to any
    // corner over this interval. Use a conservative bound and refine the hit.
    const end=add(v,a,dt);
    const speed=Math.max(...velocities.map(u=>Math.max(norm(sub(v,u)),norm(sub(end,u)))));
    let t=0;
    for(let i=0;i<48;i++) {
        if(--budget.queries<0)return null;
        const tri=points.map((x,j)=>add(x,velocities[j],t));
        const x=add(add(p,v,t),a,.5*t*t),{point,weights}=witness(x,tri);
        const delta=sub(x,point),d=norm(delta),gap=d-r;
        if(gap<=EPS) {
            const surface=velocities.reduce((z,u,j)=>add(z,u,weights[j]),ZERO);
            const relative=sub(add(v,a,t),surface);
            let normal;
            if(d>EPS)normal=delta.map(q=>q/d);
            else {
                const n=cross(sub(tri[1],tri[0]),sub(tri[2],tri[0])),length=norm(n);
                if(length<EPS)return null;
                normal=n.map(q=>q*(dot(n,relative)>0?-1:1)/length);
            }
            const vn=dot(normal,relative);
            if(gap>=-EPS&&(vn>EPS||vn>=-EPS&&dot(normal,a)>=-EPS))return null;
            return {normal,t,escape:Math.max(0,-gap),surface};
        }
        if(speed===0||gap>speed*(dt-t)+EPS)return null;
        t=Math.min(dt,t+gap/speed);
    }
    // Near grazing or rapidly deforming faces can exhaust bounded advancement.
    budget.truncated=true;
    return null;
}

function tree(items) {
    if(items.length===1)return items[0];
    const lo=[Infinity,Infinity,Infinity],hi=[-Infinity,-Infinity,-Infinity];
    for(const item of items)for(let k=0;k<3;k++) {
        lo[k]=Math.min(lo[k],item.lo[k]);hi[k]=Math.max(hi[k],item.hi[k]);
    }
    let axis=0;
    for(let k=1;k<3;k++)if(hi[k]-lo[k]>hi[axis]-lo[axis])axis=k;
    items.sort((a,b)=>a.lo[axis]+a.hi[axis]-b.lo[axis]-b.hi[axis]);
    const mid=items.length>>1;
    return {lo,hi,left:tree(items.slice(0,mid)),right:tree(items.slice(mid))};
}

export function collisionScene(input) {
    requireScene(object(input,['boxes','mesh']),'expected boxes and/or mesh');
    const {boxes=[],mesh}=input,items=[];
    requireScene(Array.isArray(boxes)&&boxes.length<=544,'at most 544 box rows');
    let blocks=0,entities=0;
    for(const [index,row] of boxes.entries()) {
        requireScene(vector(row,8,1e9)&&[0,1].includes(row[3])&&row[3]===row[7]&&
            row.slice(0,3).every((x,i)=>x<row[i+4]),'invalid box at '+index);
        const entity=!!row[3];
        if(entity)entities++;else blocks++;
        items.push({lo:row.slice(0,3),hi:row.slice(4,7),entity,id:(entity?'entity:':'block:')+index});
    }
    requireScene(blocks<=512&&entities<=32,'at most 512 block and 32 entity boxes');
    let start,end;
    if(mesh!==undefined) {
        requireScene(object(mesh,['origin','previous','current','indices','times']),'invalid mesh keys');
        const {origin=[0,0,0],previous,current=previous,indices,times=[0,1]}=mesh;
        requireScene(vector(origin,3,1e9)&&norm(origin)<=1e9&&Array.isArray(previous)&&previous.length<=18432&&
            previous.length%3===0&&vector(previous,previous.length,4096)&&vector(current,previous.length,4096),
            'expected two bounded corresponding XYZ poses');
        requireScene(Array.isArray(indices)&&indices.length>0&&indices.length<=6144&&indices.length%3===0&&
            indices.every(i=>Number.isInteger(i)&&i>=0&&i<previous.length/3),'invalid triangle indices');
        requireScene(vector(times,2,10)&&times[0]>=0&&times[1]-times[0]>=.0001,'expected pose times in 0–10 seconds');
        [start,end]=times;
        for(let i=0;i<indices.length;i+=3) {
            const ids=indices.slice(i,i+3);
            const from=ids.map(k=>add(origin,triplet(previous,k),1));
            const to=ids.map(k=>add(origin,triplet(current,k),1));
            const all=[...from,...to];
            const lo=origin.map((_,k)=>Math.min(...all.map(v=>v[k])));
            const hi=origin.map((_,k)=>Math.max(...all.map(v=>v[k])));
            const velocity=to.map((p,j)=>sub(p,from[j]).map(v=>v/(end-start)));
            const at=t=>t<start?{points:from,velocities:[ZERO,ZERO,ZERO]}:
                t>=end?{points:to,velocities:[ZERO,ZERO,ZERO]}:
                {points:from.map((p,j)=>add(p,velocity[j],t-start)),velocities:velocity};
            items.push({lo,hi,at,id:'triangle:'+i/3});
        }
    }
    requireScene(items.length,'empty scene');
    const root=tree(items.slice());
    function enabled(e) {
        const physics=e.gpu_physics;
        return !!(physics&&!e.local_space&&(mesh||physics.world_radius>0&&(blocks||entities&&physics.entity_collisions)));
    }
    function step(time,dt) {
        if(mesh) {
            dt=Math.min(dt,1/60);
            for(const t of [start,end])if(t>time+1e-12)dt=Math.min(dt,t-time);
        }
        return dt;
    }
    function first(p,v,a,dt,physics,time,budget) {
        const r=physics.radius??.08,lo=[],hi=[];
        for(let k=0;k<3;k++) {
            const turn=a[k]!==0?clamp(-v[k]/(a[k]*dt))*dt:0;
            const at=t=>p[k]+t*(v[k]+.5*a[k]*t);
            lo.push(Math.min(p[k],at(dt),at(turn))-r-EPS);
            hi.push(Math.max(p[k],at(dt),at(turn))+r+EPS);
        }
        let best;
        function visit(node) {
            if(--budget.queries<0)return;
            for(let k=0;k<3;k++)if(node.lo[k]>hi[k]||node.hi[k]<lo[k])return;
            if(node.left){visit(node.left);visit(node.right);return;}
            if(!node.at&&(!(physics.world_radius>0)||node.entity&&!physics.entity_collisions))return;
            const hit=node.at?meshTime(node,p,v,a,dt,r,time,budget):boxTime(node,p,v,a,dt,r);
            if(hit&&(!best||hit.t<best.t||hit.t===best.t&&hit.escape>best.escape))best={...hit,collider:node.id};
        }
        visit(root);
        return best;
    }
    // The renderer consumes the same triangle poses and box extents as the
    // contact index. No separate scene approximation for drawing.
    function outlines(time) {
        const lines=[];
        for(const item of items) {
            if(item.at) {
                const points=item.at(time).points;
                lines.push({kind:'triangle',points:[...points,points[0]]});
            } else {
                const kind=item.entity?'entity':'block';
                const corners=Array.from({length:8},(_,i)=>item.lo.map((x,k)=>i&(1<<k)?item.hi[k]:x));
                for(const indices of [[0,1,3,2,0],[4,5,7,6,4],[0,4],[1,5],[3,7],[2,6]])
                    lines.push({kind,points:indices.map(i=>corners[i])});
            }
        }
        return lines;
    }
    return {data:structuredClone(input),enabled,step,first,outlines,blocks,entities,triangles:items.length-boxes.length};
}

export function scenePreset(id) {
    const indices=[0,1,2,0,2,3];
    if(id==='steps')return {boxes:[
        [-1.6,-1.6,-1,0,1.6,-1.2,1,0],[-1.6,-1.2,-1,0,-.12,-.65,1,0],
        [.75,-1.2,-1,0,.9,.35,1,0],[-.65,-.65,.45,1,-.3,.2,.8,1]]};
    if(id==='slope')return {mesh:{indices,previous:[-1,-.25,-1,1,-1.35,-1,1,-1.35,1,-1,-.25,1]}};
    if(id==='lift')return {mesh:{indices,times:[.25,1.75],
        previous:[-1,-1.3,-1,1,-1.3,-1,1,-1.3,1,-1,-1.3,1],
        current:[-1,-.35,-1,1,-.35,-1,1,-.35,1,-1,-.35,1]}};
    throw new RangeError('Unknown preview scene');
}
