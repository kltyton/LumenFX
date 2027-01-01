// Optional local browser test. Run from tools/graph with Playwright on NODE_PATH.
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {createRequire} from 'node:module';
import {join} from 'node:path';
import {deflateSync} from 'node:zlib';
import assert from 'node:assert/strict';
import {crc32} from '../zip.mjs';
import {materialNodes} from '../material-nodes.mjs';

function chunk(tag,data) {
    const bytes=Buffer.alloc(data.length+12);
    bytes.writeUInt32BE(data.length);
    bytes.write(tag,4);
    bytes.set(data,8);
    bytes.writeUInt32BE(crc32(bytes.subarray(4,-4)),bytes.length-4);
    return bytes;
}
function texel(alpha) {
    const buffer=Buffer.concat([Buffer.from('89504e470d0a1a0a','hex'),
        chunk('IHDR',Buffer.from('00000001000000010806000000','hex')),
        chunk('IDAT',deflateSync(Buffer.from([0,31,156,210,alpha]))),chunk('IEND',Buffer.alloc(0))]);
    return {name:'data-'+alpha+'.png',mimeType:'image/png',buffer};
}

const {chromium}=createRequire(import.meta.url)('playwright');
const server=spawn(process.execPath,['cli.mjs','serve'],{windowsHide:true});
let browser;
try {
    const url=(await once(server.stdout,'data'))[0].toString().trim();
    browser=await chromium.launch({headless:true,executablePath:process.env.LFX_BROWSER,
        args:['--disable-background-networking','--disable-sync','--no-first-run','--disable-component-update',
            '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    const page=await browser.newPage({viewport:{width:1560,height:1000}});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.stack));
    page.on('dialog',async d=>{errors.push(d.message());await d.dismiss();});
    page.setDefaultTimeout(8000);
    await page.route('**/*',route=>route.request().url().startsWith(url)?route.continue():route.abort());
    await page.goto(url);
    const el=id=>page.locator('#'+id);
    await page.waitForFunction(()=>document.querySelector('#report').textContent.includes('128'));
    await el('samples').selectOption('lens');
    await page.waitForFunction(()=>document.querySelector('#json').textContent.includes(':lens"'));
    await el('material-tools').locator('> summary').click();
    await el('mat-demo').click();
    await el('mat-slot').selectOption('Sampler1');
    const trace=page.locator('#mat-trace button').filter({hasText:'bump ·'});
    const measured=[];
    for(const alpha of [0,1,85,255]) {
        const file=texel(alpha);
        await el('mat-image').setInputFiles(file);
        await page.waitForFunction(name=>document.querySelector('#mat-binding').textContent.includes(name),file.name);
        const value=(await trace.textContent()).split('·')[1].trim().split(/\s+/).map(Number);
        measured.push(value.map(x=>Math.round(255*x)));
    }
    console.log('RGBA8',JSON.stringify(measured));
    assert.deepEqual(measured,[0,1,85,255].map(a=>[31,156,210,a]));
    await el('mat-clear').click();
    await page.waitForFunction(()=>document.querySelector('#mat-binding').textContent.includes('资源默认值'));
    await el('mat-canvas').scrollIntoViewIfNeeded();
    await page.waitForFunction(()=>document.querySelector('#mat-canvas').getContext('2d').getImageData(0,0,1,1).data[3]===255);
    if(process.env.LFX_CAPTURE)await page.screenshot({path:join(process.env.LFX_CAPTURE,'lens.png')});
    console.log('PASS raw data in transparent RGBA8, scene preview and slot reset');
    await el('material-tools').locator('> summary').click();
    await el('domain').selectOption('material');
    const cards=page.locator('#nodes .card');
    const initial=await cards.count();
    for(const name of Object.keys(materialNodes)) {
        const add=el('palette').getByText('＋ '+name,{exact:true});
        assert.equal(await add.count(),1,name);
        await add.click();
        assert.equal(await cards.count(),initial+1,name);
        const selected=await el('selection').textContent();
        assert.ok(selected.endsWith(' · '+name),selected);
        await el('undo').click();
        assert.equal(await cards.count(),initial,name);
        assert.equal(await el('compile').isDisabled(),false,name);
    }
    assert.deepEqual(errors,[]);
    console.log('PASS material palette, create, select and undo',Object.keys(materialNodes).length);
} finally {
    await browser?.close();
    server.kill();
}
