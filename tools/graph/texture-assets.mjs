import {check,record,resourceOk} from './values.mjs';
import {crc32} from './zip.mjs';

export const textureBudget=Object.freeze({count:64,file:16*1024*1024,total:32*1024*1024,pixels:4*1024*1024});
// Only actual exported descriptors are eligible. A scene capture, an unused
// binding or a preview file can never implicitly become a pack asset.
export function materialTextures(result) {
    const table=Object.values(result.effect?.materials??{});
    return [...new Set(table.flatMap(m=>Object.values(m.textures)))].sort();
}
function inspectPng(bytes,id) {
    const bad=message=>check(false,'PNG',id,message);
    if(!(bytes instanceof Uint8Array)||bytes.length<57||bytes.length>textureBudget.file)
        bad('Expected an original PNG byte array up to 16 MiB');
    const view=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
    if(view.getUint32(0)!==0x89504e47||view.getUint32(4)!==0x0d0a1a0a)bad('Invalid PNG signature');
    let offset=8,width,height,data=0,chunks=0;
    while(offset+12<=bytes.length) {
        const size=view.getUint32(offset),end=offset+8+size;
        const type=String.fromCharCode(...bytes.subarray(offset+4,offset+8));
        if(++chunks>4096||end+4>bytes.length||crc32(bytes.subarray(offset+4,end))!==view.getUint32(end))
            bad('Invalid PNG chunk size, count or CRC');
        if(!width&&type!=='IHDR')bad('Missing PNG header');
        if(type==='IHDR') {
            if(offset!==8||size!==13)bad('Invalid or duplicate PNG header');
            width=view.getUint32(offset+8);
            height=view.getUint32(offset+12);
            if(!width||!height||width>4096||height>4096||width*height>textureBudget.pixels)
                bad('PNG axes must be 1–4096 and total pixels ≤ 4194304');
        } else if(type==='IDAT')data+=size;
        else if(type==='acTL')bad('Animated PNG is not supported');
        else if(type==='IEND') {
            if(size!==0||data===0||end+4!==bytes.length)bad('Invalid PNG end or missing image data');
            return {width,height};
        }
        offset=end+4;
    }
    bad('Missing PNG end');
}

// Validate framing, CRC and declared bounds. Image decompression remains the
// host decoder's responsibility. No local paths are serialized.
export function attachTextures(result,sources) {
    check(record(sources)&&Object.keys(sources).length>0&&Object.keys(sources).length<=textureBudget.count,
        'TEXTURES','textures','Pass 1–64 explicit PNG inputs');
    const live=materialTextures(result),assets=[...(result.assets??[])],attached=[];
    let total=0;
    for(const id of Object.keys(sources).sort()) {
        check(resourceOk(id)&&id.endsWith('.png')&&live.includes(id),'TEXTURES',id,'Not an active material texture');
        const path='assets/'+id.replace(':','/');
        check(!assets.some(asset=>asset.path===path),'TEXTURES',id,'Asset already included');
        const source=sources[id],size=inspectPng(source,id);
        total+=source.length;
        check(total<=textureBudget.total,'TEXTURES',id,'Combined PNG input exceeds 32 MiB');
        attached.push({id,...size,bytes:source.length});
        assets.push({path,bytes:new Uint8Array(source)});
    }
    const all=[...(result.report.attachedTextures??[]),...attached];
    check(all.length<=textureBudget.count&&all.reduce((n,x)=>n+x.bytes,0)<=textureBudget.total,
        'TEXTURES','textures','Combined PNG input exceeds 64 images or 32 MiB');
    const externalTextures=live.filter(id=>!all.some(a=>a.id===id));
    return {...result,assets,report:{...result.report,attachedTextures:all,externalTextures}};
}
