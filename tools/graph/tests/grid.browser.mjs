// Optional offline smoke test with Playwright and the local browser.
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {createRequire} from 'node:module';
import {join} from 'node:path';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)('playwright');
const server=spawn(process.execPath,['cli.mjs','serve'],{windowsHide:true});
let browser;
try {
    const url=(await once(server.stdout,'data'))[0].toString().trim();
    browser=await chromium.launch({headless:true,executablePath:process.env.LFX_BROWSER,
        args:['--disable-gpu','--disable-background-networking','--disable-sync','--no-first-run','--disable-component-update',
            '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    const page=await browser.newPage({viewport:{width:1536,height:1000},acceptDownloads:true});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.stack));
    page.on('dialog',async d=>{errors.push(d.message());await d.dismiss();});
    page.setDefaultTimeout(6000);
    await page.route('**/*',route=>route.request().url().startsWith(url)?route.continue():route.abort());
    await page.goto(url);
    const el=id=>page.locator('#'+id);
    const set=async(id,v)=>el(id).evaluate((i,v)=>{i.value=v;i.dispatchEvent(new Event('input'));},v);
    const shot=async name=>{
        if(process.env.LFX_CAPTURE)await el('preview').screenshot({path:join(process.env.LFX_CAPTURE,name+'.png')});
    };
    const current=async()=>Number((await el('particles').textContent()).match(/>\s*(\d+)\s/)[1]);
    await page.waitForFunction(()=>document.querySelector('#report').textContent.includes('128'));
    if(!process.env.LFX_GRID_CACHE) {
        await el('samples').selectOption('pool');
        await el('grid-tools').waitFor();
        assert.equal(await current(),220);
        assert.ok(await el('grid-depth').isDisabled());
        const narrow=(await el('preview').boundingBox()).width;
        await el('grid-expand').click();
        assert.ok((await el('preview').boundingBox()).width>narrow);
        await set('clock',.2);
        await page.waitForFunction(()=>document.querySelector('#particles').textContent.includes('-'));
        await shot('pool');
    }
    await el('samples').selectOption('diffusion');
    await page.waitForFunction(()=>document.querySelector('#grid-position').textContent==='z 3 / 5');
    assert.equal(await current(),228);
    if(process.env.LFX_GRID_CACHE) {
        await el('kernel-file').setInputFiles(process.env.LFX_GRID_CACHE);
        await page.waitForFunction(()=>document.querySelector('#kernel-status').textContent.includes('120 帧'));
        assert.equal(await el('clock').getAttribute('max'),'2');
    }
    if(process.env.LFX_GRID_CACHE)await el('grid-expand').click();
    const jump=async id=>{
        await el('grid-index').fill(String(id));
        await el('grid-index').press('Tab');
    };
    await jump(383);
    assert.equal(await el('grid-coordinates').textContent(),'(7, 7, 5)');
    assert.equal(await current(),383);
    await jump(384);
    assert.equal(await el('grid-index').inputValue(),'383');
    await jump(228);
    await set('clock',.1);
    await el('grid-axis').selectOption('xz');
    assert.equal(await el('grid-position').textContent(),'y 4 / 7');
    assert.equal(await current(),228);
    await set('grid-depth',2);
    assert.equal(await current(),212);
    await el('grid-channel').selectOption('z');
    const canvas=el('preview');
    await canvas.scrollIntoViewIfNeeded();
    const dims=await canvas.evaluate(n=>[n.clientWidth,n.clientHeight]);
    await canvas.click({position:{x:Math.round(16*dims[0]/640+1.5*41*dims[0]/640),
        y:Math.round((372-1.5*328/6)*dims[1]/390)}});
    assert.equal(await current(),81);
    assert.match(await el('particles').textContent(),/>\s*81\s+\S+\s+\S+\s+1\.000\s+0\.250/);
    await el('grid-axis').selectOption('yz');
    assert.equal(await el('grid-position').textContent(),'x 1 / 7');
    assert.equal(await current(),81);
    await el('grid-channel').selectOption('x');
    await set('grid-depth',4);
    assert.equal(await current(),84);
    if(process.env.LFX_GRID_CACHE) {
        await shot('gpu-diffusion');
        await el('leave-cache').click();
        assert.equal(await current(),84);
        assert.equal(await el('clock').getAttribute('max'),'10');
    } else await shot('diffusion');
    await el('samples').selectOption('wave');
    await el('grid-tools').waitFor({state:'hidden'});
    assert.equal(await el('grid-expand').getAttribute('aria-pressed'),'false');
    assert.deepEqual(errors,[]);
    console.log('PASS',process.env.LFX_GRID_CACHE?'GPU replay':'CPU preview','orthogonal slices, cursor, timeline and linear fallback');
} finally {
    try{await browser?.close();}finally{server.kill();}
}
