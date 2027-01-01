import {createServer} from 'node:http';
import {mkdirSync, readFileSync, writeFileSync, statSync, lstatSync, renameSync, unlinkSync} from 'node:fs';
import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {randomUUID} from 'node:crypto';
import {resourceOk} from './values.mjs';
import {compile,registry,GraphError} from './compiler.mjs';
import {bindEfkm,bindEfkmPack} from './efk-material.mjs';
import {bindMaterials} from './bind-material.mjs';
import {shade} from './shade.mjs';
import {schema} from './schema.mjs';
import {metadata} from './zip.mjs';
import {materialTextures,attachTextures,textureBudget} from './texture-assets.mjs';
import {archive} from './archive.mjs';
import {formulaFunctions} from './formula.mjs';
import {compareKernelCache,maxCacheBytes,readKernelCache} from './kernel-cache.mjs';
import {centerCell,stepKernel} from './kernel.mjs';
import {expand,extract,insert} from './modules.mjs';
import {capabilities} from './registry.mjs';
import {createParticlePreview,previewCache} from './particles.mjs';
import {openPreviewCache,comparePreviews,previewGraph,maxPreviewBytes} from './scene-cache.mjs';

const root=dirname(fileURLToPath(import.meta.url));
const json=value=>JSON.stringify(value,null,2)+'\n';
function read(file,limit=4*1024*1024) {
    if(statSync(file).size>limit) throw new GraphError('SIZE',file,'Input exceeds '+limit/1048576+' MiB');
    return JSON.parse(readFileSync(file,'utf8').replace(/^\uFEFF/,''));
}
const readPreview=file=>openPreviewCache(read(file,maxPreviewBytes));
function write(path,text) {
    if(lstatSync(path,{throwIfNoEntry:false})?.isSymbolicLink()) throw new Error('Refusing symbolic link '+path);
    try { if(readFileSync(path).equals(Buffer.from(text))) return 'unchanged'; }
    catch(e) { if(e.code!=='ENOENT') throw e; }
    const tmp=path+'.'+randomUUID()+'.tmp';
    writeFileSync(tmp,text,{flag:'wx'});
    try { renameSync(tmp,path); } catch(e) { unlinkSync(tmp); throw e; }
    return 'written';
}
function folderFile(folder,path) {
    let dir=resolve(folder);
    mkdirSync(dir,{recursive:true});
    const pieces=path.split('/');
    const name=pieces.pop();
    for(const piece of pieces) {
        dir=join(dir,piece);
        const item=lstatSync(dir,{throwIfNoEntry:false});
        if(item && (!item.isDirectory()||item.isSymbolicLink())) throw new Error('Not a directory: '+dir);
        if(!item) mkdirSync(dir);
    }
    return join(dir,name);
}
function pack(folder,result) {
    const file=folderFile(folder,result.path);
    const meta=join(folder,'pack.mcmeta');
    if(!lstatSync(meta,{throwIfNoEntry:false})) {
        writeFileSync(meta,json(metadata(result)),{flag:'wx'});
    }
    for(const asset of result.assets??[])write(folderFile(folder,asset.path),asset.bytes);
    return {file,status:write(file,json(result.surface??result.effect))};
}
function serve(port) {
    const files=new Map([['/','index.html'],...['boids','impact','evaporation','condensation','cascade','pearl','lens','iris','signal','wave','pool','diffusion','whorl','chime','duet','chord','loom','smoke','helix','facets','bronze','medium','dusk'].map(k=>['/examples/'+k+'.lfxgraph','examples/'+k+'.lfxgraph']),
        ...['trace.html','trace.css','trace.mjs','trace-view.mjs','review.html','review.css','review.mjs','review-view.mjs','diagnostics.mjs','scene-cache.mjs','medium-tables.mjs','editor.mjs','fields.mjs','snapshots.mjs','zip.mjs','texture-assets.mjs','texture-panel.mjs','editor.css','preview.mjs','grid-view.mjs','gizmo.mjs','compiler.mjs','registry.mjs','lower.mjs','values.mjs','material.mjs','material-interface.mjs','material-nodes.mjs','shade.mjs','bitmap.mjs','material-view.mjs',
            'dispatch.mjs','event-chain.mjs','modules.mjs','keys.mjs','formula.mjs','kernel.mjs','kernel-cache.mjs','schema.mjs','particles.mjs','plane.mjs','scene.mjs','tracks.mjs','post.mjs'].map(k=>['/'+k,k])]);
    const server=createServer((req,res)=>{
        if (req.method!=='GET'||!files.has(req.url)||req.headers.host!=='127.0.0.1:'+server.address().port) {
            res.writeHead(404).end(); return;
        }
        const path=files.get(req.url);
        try {
            const data=readFileSync(join(root,path));
            res.writeHead(200,{'Content-Type':({'html':'text/html','mjs':'text/javascript','css':'text/css'}[path.split('.').pop()]??'application/json')+'; charset=UTF-8',
                'X-Content-Type-Options':'nosniff','Cache-Control':'no-cache',
                'Content-Security-Policy':"default-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'"}).end(data);
        } catch(e) { console.error(e.message); res.writeHead(500).end(); }
    });
    server.listen(port,'127.0.0.1',()=>console.log('http://127.0.0.1:'+server.address().port+'/'));
}
function includePNGs(result,args) {
    const live=materialTextures(result),sources={};
    let total=0;
    for(const binding of args) {
        const split=binding.indexOf('='),id=binding.slice(0,split),file=binding.slice(split+1);
        if(split<1||!file||!live.includes(id)||Object.hasOwn(sources,id))
            throw new GraphError('TEXTURES',id,'Choose a distinct active ID and a PNG file: namespace:textures/map.png=file.png');
        const stat=statSync(file);
        total+=stat.size;
        if(!stat.isFile()||stat.size>textureBudget.file||total>textureBudget.total)
            throw new GraphError('TEXTURES',id,'Expected a PNG within the 16 MiB file / 32 MiB pack limits');
        sources[id]=readFileSync(file);
    }
    return attachTextures(result,sources);
}
// Front ends such as the Blender extension can place assets beside a graph.
// Only read PNGs referenced by its compiled descriptors. Never crawl a folder.
function siblingTextures(result,project) {
    const bindings=[];
    for(const id of materialTextures(result)) {
        if(id==='lumenfx:textures/misc/white.png'||id==='lumenfx:textures/misc/flat_normal.png')continue;
        if(!resourceOk(id)||!id.endsWith('.png'))throw new GraphError('TEXTURES',id,'Expected PNG ID');
        let file=dirname(resolve(project));
        for(const part of ['assets',...id.replace(':','/').split('/')]) {
            file=join(file,part);
            const stat=lstatSync(file,{throwIfNoEntry:false});
            if(!stat||stat.isSymbolicLink())throw new GraphError('TEXTURES',id,'Missing asset or linked path');
        }
        bindings.push(id+'='+file);
    }
    return bindings.length?includePNGs(result,bindings):result;
}

async function run([command,input,out,params,...files]) {
    switch(command) {
        case 'serve': serve(Number(input??0)); return;
        case 'schema': return schema();
        case 'registry': return registry;
        case 'capabilities': return capabilities();
        case 'functions': return formulaFunctions;
        case 'inspect-preview':
            if(!input)break;
            return readPreview(input).summary;
        case 'compare-previews':
            if(!input||!out)break;
            return comparePreviews(readPreview(input),readPreview(out));
        case 'bake-preview': {
            if(!input||!out)break;
            const options=read(out);
            if(!options||Array.isArray(options)||typeof options!=='object'||
                Object.keys(options).some(k=>!['time','emitter','track','id','relative','anchors','mode'].includes(k)))
                throw new GraphError('PREVIEW',out,'Use mode, time, id, relative, emitter, anchors or track');
            return previewGraph(readPreview(input),options);
        }
        case 'bind-efkmat': {
            if(!input||!out||!params||files.length>1)break;
            if(statSync(out).size>4194304)throw new GraphError('SIZE',out,'Material exceeds 4 MiB');
            if(!files.length)return bindEfkm(read(input),readFileSync(out),read(params));
            const result=bindEfkmPack(read(input),readFileSync(out),read(params));
            for(const asset of result.assets) {
                const dest=folderFile(files[0],asset.path);
                const item=lstatSync(dest,{throwIfNoEntry:false});
                if(!item)writeFileSync(dest,asset.source,{flag:'wx'});
                else if(!item.isFile()||item.size!==asset.source.length||readFileSync(dest,'utf8')!==asset.source)
                    throw new GraphError('VERTEX',asset.path,'Existing shader differs. Choose another vertex.id');
            }
            return result.effect;
        }
        case 'bind-material':
            if(!input||!out||!params||files.length)break;
            return bindMaterials(read(input),read(out),read(params));
        case 'shade': {
            if(!input)break;
            const options=out?read(out):{};
            if(!options||typeof options!=='object'||Array.isArray(options))throw new GraphError('SHADE',out,'Expected shade options');
            const {overrides,...frame}=options;
            return shade(compile(read(input),{overrides}),frame);
        }
        case 'preview': {
            if(!input)break;
            const options=out?read(out):{};
            if(!options||Array.isArray(options)||typeof options!=='object'||
                Object.keys(options).some(k=>!['overrides','path','floor','scene','times','limit'].includes(k)))
                throw new GraphError('PREVIEW',out,'Expected overrides, path, floor, scene, times or limit');
            const {effect,assets,report}=compile(read(input),{overrides:options.overrides});
            if(!effect)throw new GraphError('TARGET',input,'Expected a scene or particle graph');
            const frame=createParticlePreview(effect,assets,options);
            return {id:report.id,...previewCache(frame,options.times??[0,.5,1,1.5,2],options)};
        }
        case 'extract': {
            if(!input||!out)break;
            return extract(read(input),out.split(','),{module:params});
        }
        case 'insert': {
            if(!input||!out)break;
            return insert(read(input),read(out),{bindings:params?read(params):{}}).project;
        }
        case 'expand': {
            if(!input)break;
            const graph=read(input);
            compile(graph);
            return expand(graph).project;
        }
        case 'compare-cache': {
            if(!input||!out)break;
            const {kernel,reference}=compile(read(input));
            if(!kernel)throw new GraphError('TARGET',input,'Expected a compute project');
            if(statSync(out).size>maxCacheBytes)throw new GraphError('SIZE',out,'Cache exceeds 32 MiB');
            return compareKernelCache(reference,await readKernelCache(readFileSync(out),kernel));
        }
        case 'compare': {
            if(!input||!out||!params)break;
            const {reference}=compile(read(input));
            const frames=Number(out), observed=read(params);
            if(!reference||!Number.isInteger(frames)||frames<1||frames>600)
                throw new GraphError('TARGET',input,'Expected a compute project and 1–600 frames');
            const {count,steps,ir}=reference;
            if(count*steps*frames*(1+ir.length)>25000000)
                throw new GraphError('BUDGET',input,'Reduce reference sample or frame count');
            if(!Array.isArray(observed)||observed.length!==4*count||!observed.every(Number.isFinite))
                throw new GraphError('TYPE',params,'Expected count × 4 numeric results');
            let state=new Float32Array(4*count);
            state[centerCell(reference)*4]=1;
            for(let frame=0;frame<frames;frame++)
                state=stepKernel(reference,state,{time:frame/60,delta:1/60/steps});
            let maxError=0, sum=0, index=0;
            for(let i=0;i<state.length;i++) {
                const error=Math.abs(observed[i]-state[i]);
                if(error>maxError){maxError=error;index=i;}
                sum+=error*error;
            }
            return {count,frames,steps,maxError,index,rmse:Math.sqrt(sum/state.length)};
        }
        case 'docs':
            for(const [op,s] of Object.entries(registry)) {
                console.log('## '+op+' · '+s.stage+' → '+s.output+'\n');
                console.log('| Port | Type | Default | Range / Choices |\n| --- | --- | --- | --- |');
                for(const [name,p] of Object.entries(s.ports)) {
                    const range=p.options?.join(', ')??(p.min!=null||p.max!=null?(p.min??'−∞')+' … '+(p.max??'∞'):'');
                    console.log('| '+[name,p.type,JSON.stringify(p.value)??'required',range].join(' | ')+' |');
                }
                console.log();
            }
            return;
        case 'bundle-local': case 'bundle-textures': case 'bundle': {
            if(command==='bundle-local'&&params)break;
            if(!input||!out||!out.endsWith('.zip'))break;
            const textures=command==='bundle-textures';
            if(textures&&!params)break;
            let result=compile(read(input),{overrides:!textures&&params?read(params):{}});
            if(textures)result=includePNGs(result,[params,...files]);
            if(command==='bundle-local')result=siblingTextures(result,input);
            if(result.post)throw new GraphError('TARGET',input,'Use emit with a Java post-process host');
            if(result.kernel) throw new GraphError('TARGET',input,'Use emit for standalone compute kernels');
            const bytes=archive(result,metadata(result));
            writeFileSync(out,bytes,{flag:'wx'});
            return {...result.report,file:resolve(out),bytes:bytes.length};
        }
        case 'check': case 'build': case 'emit': case 'resources': {
            if (!input || (command==='build'&&!out)) break;
            const overridePath=command==='build'?params:out;
            const result=compile(read(input),{overrides:overridePath?read(overridePath):{}});
            if(result.post&&command!=='emit'&&command!=='check')
                throw new GraphError('TARGET',input,'Use emit with a Java post-process host');
            if(command==='resources') {
                if(result.kernel)throw new GraphError('TARGET',input,'Standalone compute output needs a consumer');
                if(result.surface)return {surface:result.surface,assets:{}};
                return {effect:result.effect,assets:Object.fromEntries((result.assets??[]).map(a=>
                    [a.path,Buffer.from(a.bytes).toString('base64')]))};
            }
            if(command==='emit'&&result.assets?.length)throw new GraphError('TARGET',input,
                'Vector fields require binary resources. Use build, bundle or resources');
            if(command==='emit') return result.kernel??result.surface??result.post??result.effect;
            if(command==='build'&&result.kernel)throw new GraphError('TARGET',input,'Use emit for standalone compute kernels');
            return {...result.report,...(command==='build'?pack(out,result):{})};
        }
    }
    throw new GraphError('USAGE','cli','check|emit|resources <project> [params.json] • bind-efkmat <effect> <material.efkmat> <options.json> [pack-directory] • bind-material <effect> <project> <slots.json> • shade <project> [sample.json] • preview <project> [options.json] • inspect-preview <file> • compare-previews <a> <b> • bake-preview <file> <options.json> • extract <project> <id,id,...> [module] • insert <project> <fragment> [bindings.json] • expand <project> • build|bundle <project> <pack> [params.json] • bundle-local <project> <pack.zip> • bundle-textures <project> <pack.zip> <resourceId=PNG>... • compare-cache <compute project> <lfkc> • compare <compute project> <frames> <readback> • registry • capabilities • functions • schema • docs • serve [port]');
}
try {
    const output=await run(process.argv.slice(2));
    if(output!==undefined) process.stdout.write(json(output));
} catch(e) {
    process.stderr.write(json(e instanceof GraphError?e:{code:e.code??'INPUT',message:e.message}));
    process.exitCode=1;
}
