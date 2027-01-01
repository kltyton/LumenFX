// Shared ZIP32 writer. Browsers store the bytes, Node injects raw deflate.
const utf8=new TextEncoder();
const table=Uint32Array.from({length:256},(_,i)=>{
    for(let bit=0;bit<8;bit++)i=(i>>>1)^((i&1)?0xedb88320:0);
    return i;
});
export function crc32(data) {
    let c=0xffffffff;
    for(const b of data)c=(c>>>8)^table[(c^b)&255];
    return (c^0xffffffff)>>>0;
}
export function metadata(result) {
    return {pack:{description:'LumenFX · '+result.report.id,pack_format:34,min_format:15,
        max_format:200,supported_formats:{min_inclusive:15,max_inclusive:200}}};
}
export function zip(result,meta=metadata(result),compress) {
    if(!result.effect&&!result.surface)throw new TypeError('Only effects and surface profiles are loadable packs');
    const entries=[{path:'pack.mcmeta',bytes:utf8.encode(JSON.stringify(meta))},
        {path:result.path,bytes:utf8.encode(JSON.stringify(result.surface??result.effect))},...(result.assets??[])];
    const chunks=[],directory=[];
    let size=0,dirSize=0;
    for(const {path,bytes} of entries) {
        const name=utf8.encode(path),payload=compress?compress(bytes):bytes;
        const entry=new DataView(new ArrayBuffer(30));
        entry.setUint32(0,0x04034b50,true);
        entry.setUint16(4,20,true);
        entry.setUint16(6,0x800,true);
        entry.setUint16(8,compress?8:0,true);
        entry.setUint16(12,33,true);
        entry.setUint32(14,crc32(bytes),true);
        entry.setUint32(18,payload.length,true);
        entry.setUint32(22,bytes.length,true);
        entry.setUint16(26,name.length,true);
        const index=new DataView(new ArrayBuffer(46));
        index.setUint32(0,0x02014b50,true);
        index.setUint16(4,20,true);
        new Uint8Array(index.buffer).set(new Uint8Array(entry.buffer,4),6);
        index.setUint32(42,size,true);
        directory.push(new Uint8Array(index.buffer),name);
        chunks.push(new Uint8Array(entry.buffer),name,payload);
        size+=30+name.length+payload.length;
        dirSize+=46+name.length;
    }
    const end=new DataView(new ArrayBuffer(22));
    end.setUint32(0,0x06054b50,true);
    end.setUint16(8,entries.length,true);
    end.setUint16(10,entries.length,true);
    end.setUint32(12,dirSize,true);
    end.setUint32(16,size,true);
    const data=new Uint8Array(size+dirSize+22);
    let at=0;
    for(const part of [...chunks,...directory,new Uint8Array(end.buffer)]) {
        data.set(part,at);
        at+=part.length;
    }
    return data;
}
