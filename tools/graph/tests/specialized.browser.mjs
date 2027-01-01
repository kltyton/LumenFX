// Optional offline smoke test with Playwright and the local browser.
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import {join} from 'node:path';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)('playwright');
const server=spawn(process.execPath,['cli.mjs','serve'],{windowsHide:true});
let browser;
try {
    const url=(await once(server.stdout,'data'))[0].toString().trim();
    browser=await chromium.launch({headless:true,executablePath:process.env.LFX_BROWSER,
        args:['--disable-background-networking','--disable-sync','--no-first-run','--disable-component-update',
            '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    const page=await browser.newPage({viewport:{width:1536,height:1000},acceptDownloads:true});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.stack));
    page.on('dialog',async d=>{errors.push(d.message());await d.dismiss();});
    page.setDefaultTimeout(6000);
    await page.route('**/*',route=>route.request().url().startsWith(url)?route.continue():route.abort());
    await page.goto(url);
    const el=id=>page.locator('#'+id);
    const capture=async name=>{
        if(process.env.LFX_CAPTURE)await page.screenshot({path:join(process.env.LFX_CAPTURE,name+'.png')});
    };
    async function sample(name) {
        await el('samples').selectOption(name);
        await page.waitForFunction(name=>document.querySelector('#json').textContent.includes(':'+name+'"'),name);
    }
    async function download(id='compile') {
        const ready=page.waitForEvent('download');
        await el(id).click();
        const file=await ready;
        const bytes=await readFile(await file.path());
        return file.suggestedFilename().endsWith('.zip')?bytes:JSON.parse(bytes);
    }
    await page.waitForFunction(()=>document.querySelector('#report').textContent.includes('128'));
    const only=process.argv[2];
    if(only)assert.ok(['post','authoring','medium','snapshots','trace','kernel-cache'].includes(only));
    if(only==='kernel-cache') {
        await el('samples').selectOption('wave');
        await el('load-cache').waitFor();
        const source=process.env.LFX_KERNEL_CACHE;
        assert.ok(source,'Set LFX_KERNEL_CACHE to a 180-frame CheckKernel wave capture');
        await el('kernel-file').setInputFiles(source);
        await page.waitForFunction(()=>document.querySelector('#kernel-status').textContent.includes('180 帧'));
        assert.equal(await el('clock').getAttribute('max'),'3');
        await el('clock').evaluate(i=>{i.value='1.5';i.dispatchEvent(new Event('input'));});
        const before=await el('particles').textContent();
        const bytes=await readFile(source);
        const center=frame=>bytes.readFloatLE(56+(frame*128+64)*16).toFixed(3);
        assert.equal(before.match(/\n\s*64\s+([^\s]+)/)[1],center(90));
        await el('step').click();
        assert.equal((await el('particles').textContent()).match(/\n\s*64\s+([^\s]+)/)[1],center(91));
        await el('samples-table').evaluate(el=>el.open=true);
        await capture('kernel-cache');
        bytes[56]^=1;
        await el('kernel-file').setInputFiles({name:'bad.lfkc',mimeType:'application/octet-stream',buffer:bytes});
        await page.waitForFunction(()=>document.querySelector('#kernel-status').textContent.includes('数据已损坏'));
        assert.equal(await el('clock').getAttribute('max'),'3');
        await el('leave-cache').click();
        assert.equal(await el('clock').getAttribute('max'),'10');
        assert.equal(await el('clock').inputValue(),'0');
        assert.ok(await el('leave-cache').isDisabled());
        console.log(browser.version(),'GPU playback, seek, step, damaged load, CPU resume passed');
    }
    if(!only||only==='post') {
        await sample('dusk');
        assert.equal((await download()).Settings.SceneFringeIntensity,9);
        assert.ok(!await el('surface-pack').isVisible());
        const pixel=()=>el('preview').evaluate(c=>Array.from(c.getContext('2d').getImageData(284,163,1,1).data));
        await el('split').fill('100');
        const before=await pixel();
        await el('split').fill('0');
        assert.notDeepEqual(await pixel(),before);
        const png=await el('preview').screenshot();
        await el('still').setInputFiles({name:'chart.png',mimeType:'image/png',buffer:png});
        await el('split').fill('100');
        await page.waitForFunction(x=>document.querySelector('#preview').getContext('2d').getImageData(284,163,1,1).data
            .some((n,i)=>n!==x[i]),before);
        await el('chart').click();
        assert.deepEqual(await pixel(),before);
        await el('split').fill('45');
        await capture('dusk');
        console.log(browser.version(),'post component export + local image preview + split comparison passed');
    }
    if(!only||only==='authoring') {
        await sample('chime');
        assert.equal(await el('cue').locator('option').count(),10);
        await el('cue').selectOption({index:8});
        await el('seek').click();
        assert.equal(await el('time').textContent(),'2.00s');
        await el('samples-table').locator('summary').click();
        await el('particle-rows').locator('button').first().click();
        assert.match(await el('track-name').textContent(),/notes/);
        assert.equal((await download()).emitters[0].bursts.length,10);
        await capture('chime');
        await sample('helix');
        assert.equal((await download()).splats.length,64);
        assert.ok(!await el('markers').isVisible());
        await capture('helix');
        await sample('bronze');
        assert.ok(!await el('playback').isVisible());
        await el('wet').fill('50');
        assert.equal(await el('wet-value').textContent(),'50%');
        await el('properties').locator('select').nth(1).selectOption('nearest');
        assert.equal((await download()).material.normal_filter,'nearest');
        const archive=await download('surface-pack');
        assert.ok(archive.includes(Buffer.from('assets/lfx_lab/lumenfx/entity_surfaces/bronze.json')));
        await el('undo').click();
        assert.equal((await download()).material.normal_filter,'linear');
        await capture('bronze');
        await sample('whorl');
        assert.ok((await download()).includes(Buffer.from('.lfvf')));
        console.log(browser.version(),'marker seek + particle pin, 64 splats, wet slider + nearest + undo + ZIP, LFVF ZIP passed');
    }
    if(!only||only==='snapshots') {
        await sample('facets');
        const source=await download();
        assert.equal(source.splats.length,48);
        assert.equal(source.lights.length,1);
        assert.ok(!JSON.stringify(source).includes('palette'));
        await page.locator('.card h4').filter({hasText:'crystal'}).click();
        const vertices=el('properties').getByRole('textbox',{name:'vertices',exact:true});
        const saved=await vertices.inputValue();
        await vertices.fill('[0,0,0]');
        await vertices.press('Tab');
        assert.ok(await el('compile').isDisabled());
        assert.match(await el('report').textContent(),/MESH/);
        await el('undo').click();
        assert.equal(await vertices.inputValue(),saved);
        assert.deepEqual(await download(),source);
        await capture('facets');
        console.log(browser.version(),'mesh array edit, invalid index diagnostic, undo and baked resource passed');
    }
    if(!only||only==='medium') {
        await sample('medium');
        assert.match(await el('report').textContent(),/9.33 \/ 128 MiB/);
        assert.match(await el('report').textContent(),/108[.]0 KiB/);
        const liquid=await download();
        assert.equal(liquid.materials.clear.depth_write,true);
        assert.match(liquid.materials.clear.custom_glsl,/vUv[.]x/);
        const resolution=el('properties').locator('label').filter({hasText:'resolution'}).locator('input');
        await resolution.fill('49'); await resolution.press('Enter');
        assert.ok(await el('compile').isDisabled());
        assert.match(await el('report').textContent(),/MEDIUM/);
        await resolution.fill('48'); await resolution.press('Enter');
        assert.equal((await download()).emitters[0].gpu_physics.resolution,48);
        await capture('medium');
        console.log(browser.version(),'two-phase material + depth write + liquid grid limits passed');
    }
    if(only==='trace') {
        await page.goto(url+'trace.html');
        await el('file').setInputFiles(process.env.LFX_TRACE_BEFORE);
        await page.waitForFunction(()=>document.querySelector('#status').textContent.includes('计数异常'));
        const n=Number((await el('count').textContent()).split(' ')[0]);
        assert.ok(n>0);
        assert.ok((await el('status').textContent()).includes('计数异常 '+n+' 次'));
        await el('alert').click();
        assert.match(await el('position').textContent(),/#2\s/);
        await el('file').setInputFiles(process.env.LFX_TRACE_AFTER);
        await page.waitForFunction(()=>document.querySelector('#status').textContent.includes('计数异常 0 次'));
        assert.ok(await el('alert').isDisabled());
        await el('metric').selectOption('trackedBytes');
        await el('peak').click();
        await el('metric').selectOption('recordingNanos');
        await el('peak').click();
        await capture('trace');
        const before=await download('json');
        assert.ok(before.rows.length>0&&before.summary.peak>0);
        const ready=page.waitForEvent('download');
        await el('binary').click();
        const data=await readFile(await (await ready).path());
        await el('file').setInputFiles({name:'copy.lftr',mimeType:'application/octet-stream',buffer:data});
        await page.waitForFunction(()=>document.querySelector('#name').textContent==='copy.lftr'&&!document.querySelector('#body').hidden);
        assert.deepEqual(await download('json'),before);
        console.log(browser.version(),'trace before',n,'after',before.rows.length,'LFTR round trip passed');
    }
    assert.deepEqual(errors,[]);
} finally {
    await browser?.close();
    server.kill();
}
