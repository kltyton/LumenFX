import {attachTextures,materialTextures,textureBudget} from './texture-assets.mjs';
import {zip} from './zip.mjs';

// Keep packaging opt-in, separate from temporary swatch images. Inputs are
// cleared whenever the project or the set of live material descriptors changes.
export function texturePanel(panel,download) {
    const select=panel.querySelector('select'),file=panel.querySelector('input');
    const [remove,save]=panel.querySelectorAll('button');
    const status=panel.querySelector('output');
    let result,key,epoch=0;
    const chosen=new Map();
    function update() {
        const data=chosen.get(select.value);
        remove.disabled=!data;
        save.disabled=!chosen.size;
        status.textContent=(data?.name??'由现有资源包提供')+' · 已选择 '+chosen.size+' 张';
    }
    select.onchange=update;
    remove.onclick=()=>{epoch++;chosen.delete(select.value);file.value='';update();};
    file.onchange=()=>{
        const png=file.files[0];
        if(!png)return;
        file.value='';
        const others=[...chosen].filter(([id])=>id!==select.value);
        if(others.length>=textureBudget.count||png.size>textureBudget.file||
            others.reduce((n,[,item])=>n+item.size,png.size)>textureBudget.total) {
            status.textContent='最多 64 张，单张 16 MiB，合计 32 MiB。';
            return;
        }
        epoch++;
        chosen.set(select.value,png);
        update();
    };
    save.onclick=async()=>{
        const id=++epoch;
        save.disabled=true;
        try {
            const files={};
            for(const [name,png] of chosen) {
                files[name]=new Uint8Array(await png.arrayBuffer());
                if(id!==epoch)return;
            }
            const packed=attachTextures(result,files);
            download(result.path.split('/').pop().slice(0,-5)+'.zip',new Blob([zip(packed)],{type:'application/zip'}));
            status.textContent='已打包 '+chosen.size+' 张，依赖外部贴图 '+packed.report.externalTextures.length+' 张。';
        } catch(e) {
            if(id===epoch)status.textContent=[e.path,e.message].filter(Boolean).join(' · ');
        } finally {
            if(id===epoch)save.disabled=false;
        }
    };
    return next=>{
        result=next;
        epoch++;
        const names=next?materialTextures(next):[];
        panel.hidden=!names.length;
        const signature=JSON.stringify([next?.report.id,names]);
        if(signature!==key) {
            chosen.clear();
            file.value='';
            key=signature;
            select.replaceChildren(...names.map(name=>new Option(name,name)));
        }
        update();
    };
}
