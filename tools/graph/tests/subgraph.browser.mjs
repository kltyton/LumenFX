// Optional local Edge/Chromium authoring test. No external requests or game launches.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import {join} from 'node:path';
const {chromium}=createRequire(import.meta.url)('playwright');
const server=spawn(process.execPath,['cli.mjs','serve'],{windowsHide:true});
let browser;
try {
    const url=(await once(server.stdout,'data'))[0].toString().trim();
    browser=await chromium.launch({headless:true,executablePath:process.env.LFX_BROWSER,
        args:['--disable-background-networking','--disable-sync','--no-first-run','--disable-component-update',
            '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
    const page=await browser.newPage({viewport:{width:1536,height:1060},acceptDownloads:true});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.stack));
    page.on('dialog',async d=>{errors.push(d.message());await d.dismiss();});
    page.setDefaultTimeout(5000);
    await page.route('**/*',route=>route.request().url().startsWith(url)?route.continue():route.abort());
    await page.goto(url);
    const el=id=>page.locator('#'+id);
    const title=name=>page.locator('.card h4').filter({hasText:new RegExp('^'+name)});
    const download=async(id='compile')=>{
        const ready=page.waitForEvent('download');
        await el(id).click();
        return JSON.parse(await readFile(await (await ready).path(),'utf8'));
    };
    const capture=async name=>{
        if(process.env.LFX_CAPTURE)await page.screenshot({path:join(process.env.LFX_CAPTURE,name+'.png')});
    };
    const field=key=>page.locator('.key-fields [data-key="'+key+'"]');
    const fill=async(locator,text)=>{await locator.fill(text);await locator.press('Tab');};
    const choose=async name=>{
        await el('samples').selectOption(name);
        await page.waitForFunction(name=>document.getElementById('json').textContent.includes(':'+name+'"'),name);
    };
    await page.waitForFunction(()=>document.querySelector('#report').textContent.includes('128')).catch(async error=>{
        throw new Error([...errors,await el('report').textContent(),error.message].join('\n'));
    });
    const only=process.argv[2];
    if(only)assert.ok(['groups','keys','library','stages','frame','nested','events','anchors','rewire','range'].includes(only));
    if(!only||only==='rewire') {
        await choose('chord');
        await title('rhythm').click();
        const original=await download();
        await page.locator('#definition > select').selectOption('echo');
        const panel=page.locator('#definition details').first();
        await panel.locator('summary').click();
        const chooseSource=panel.locator('[aria-label="选择来源"]');
        assert.equal(await chooseSource.locator('option').filter({hasText:/^echo$/}).count(),0);
        await chooseSource.selectOption({label:'score'});
        await capture('shared-wire');
        await panel.getByRole('button').click();
        const edited=await download();
        assert.notDeepEqual(edited.emitters[1].bursts,original.emitters[1].bursts);
        assert.deepEqual(edited.emitters[0].bursts,original.emitters[0].bursts);
        await el('undo').click();
        assert.deepEqual(await download(),original);
        console.log(browser.version(),'reconnected an internal named source, preserved the independent channel and undid the edit');
    }
    if(!only||only==='range') {
        await choose('impact');
        if(!await el('host-path').isVisible())await page.locator('#host-tools > summary').click();
        await page.locator('#cache-tools > summary').click();
        await el('cache-end').fill('10');
        await el('capture-range').click();
        assert.match(await el('cache-note').textContent(),/16384/);
        await el('cache-end').fill('1.15');
        await el('cache-start').fill('0.4');
        const result=await download('capture-range');
        assert.equal(result.frames.length,24);
        assert.equal(result.frames[0].time,.4);
        assert.equal(result.frames.at(-1).time,1.15);
        assert.ok(result.frames.at(-1).rows.some(r=>r.event?.type==='collision'));
        await capture('range-cache');
        console.log(browser.version(),'bounded interval export, exact endpoints, budget diagnostics and collision rows passed');
    }
    if(!only||only==='nested') {
        await choose('chord');
        const original=await download();
        await title('rhythm').click();
        await title('first').click({modifiers:['Shift']});
        for(const name of ['PhrasePart','Suite']) {
            await el('branch-name').fill(name);
            await el('collapse').click();
            assert.equal(await page.locator('.branch.selected [data-output="echo"]').count(),1);
            assert.deepEqual(await download(),original);
        }
        const bundle=await download('module');
        assert.equal(bundle.forwards.echo.ref,'first');
        assert.deepEqual(Object.keys(bundle.modules).sort(),['Phrase','PhrasePart','Rhythm']);
        const nested=page.locator('#definition select[aria-label="编辑子图内部节点"]');
        for(const [i,name] of ['first','rhythm','score','accent'].entries())await nested.nth(i).selectOption(name);
        await fill(page.locator('#definition label').filter({hasText:'level'}).locator('input'),'0.7');
        const edited=await download();
        assert.notDeepEqual(edited.emitters[1].bursts,original.emitters[1].bursts);
        await el('fit').click();
        await el('definition').scrollIntoViewIfNeeded();
        await capture('nested-outputs');
        await el('undo').click();
        assert.deepEqual(await download(),original);
        await el('detach').click();
        assert.equal(await page.locator('.branch').count(),0);
        assert.deepEqual(await download(),original);
        console.log(browser.version(),'nested edits, forwarded wires, exported dependencies, undo and detach passed');
    }
    if(!only||only==='events') {
        await choose('impact');
        const original=await download();
        await el('fit').click();
        if(!await el('host-path').isVisible())await page.locator('#host-tools > summary').click();
        await el('host-path').selectOption('line');
        await el('locate-parent').click();
        assert.match(await el('track-name').textContent(),/stream/);
        assert.ok(await el('contact').locator('option').count()>1);
        await el('contact').selectOption('2');
        await el('seek-contact').click();
        const parent=await download('capture-frame');
        assert.ok(parent.frames[0].time>parent.events[0].time);
        const found=parent.frames[0].rows.find(r=>r.id===parent.events[0].parent);
        assert.ok(Math.abs(found.position[1]+1)<1e-7);
        await capture('contact-track');
        await el('locate-event').click();
        assert.match(await el('track-data').textContent(),/collision #1/);
        const child=await download('capture-frame');
        assert.equal(child.frames[0].time,child.events[0].time);
        assert.equal(child.frames[0].rows.find(r=>r.id===child.events[0].id).event.impact,1);
        await fill(el('floor'),'');
        assert.equal(await el('event-jump').isVisible(),false);
        await fill(el('floor'),'-0.8');
        assert.ok(await el('event-jump').isVisible());
        assert.deepEqual(await download(),original);
        await page.locator('#dispatch-tools summary').click();
        await el('dispatch-pass').selectOption({index:1});
        assert.match(await el('dispatch-note').textContent(),/RAW|WAW|WAR/);
        await el('dispatch-note').scrollIntoViewIfNeeded();
        await capture('dispatch-inspection');
        console.log(browser.version(),'contact scrubbing, child inheritance, cache export, plane controls and dispatch inspection passed');
    }
    if(!only||only==='anchors') {
        for(const [name,id,key] of [['chime','shell','size'],['helix','spiral','position'],['whorl','wind','position']]) {
            await choose(name);
            await el('scene').selectOption(id);
            await el('focus').click();
            await el('view').selectOption('front');
            const before=await download('save');
            const [x,y,w]=await el('preview').evaluate(e=>{
                const r=e.getBoundingClientRect();
                return [r.left+e.clientLeft+406*e.clientWidth/640,r.top+e.clientTop+195*e.clientHeight/390,e.clientWidth/640];
            });
            await page.mouse.move(x,y);
            await page.mouse.down();
            await page.mouse.move(x+64*w,y,{steps:6});
            await page.mouse.up();
            const after=await download('save');
            const prop=doc=>doc.nodes.find(n=>n.id===id).in[key];
            assert.ok(prop(after)[0]>(prop(before)?.[0]??0));
            assert.equal(await el('compile').isDisabled(),false);
            await el('fit').click();
            await capture('gizmo-'+id);
            await el('undo').click();
            assert.deepEqual(await download('save'),before);
        }
        console.log(browser.version(),'shape extent, procedural position and offline field origin gizmos passed');
    }
    if(!only||only==='frame') {
        await choose('loom');
        await el('fit').click();
        const zoom=Number(await el('zoom').inputValue());
        assert.ok(await el('viewport').evaluate(v=>{
            const box=v.getBoundingClientRect();
            return [...document.querySelectorAll('.card')].every(e=>{
                const r=e.getBoundingClientRect();
                return r.right<=box.right&&r.left>=box.left&&r.top>=box.top&&r.bottom<=box.bottom;
            });
        }));
        await capture('fit-loom');
        await el('fit').click({modifiers:['Shift']});
        assert.ok(Number(await el('zoom').inputValue())>zoom);
        await el('fit').click();
        console.log(browser.version(),'full workspace framing and Shift-to-frame selection passed');
    }
    if(!only||only==='stages') {
        await choose('loom');
        await el('domain').selectOption('event');
        assert.equal(await page.locator('#palette button').filter({hasText:'on_event · death'}).count(),1);
        assert.equal(await page.locator('#palette button').filter({hasText:'world_contacts'}).count(),0);
        await el('domain').selectOption('physics');
        assert.equal(await page.locator('#palette button').filter({hasText:'world_contacts'}).count(),1);
        await page.locator('#project-panel summary').click();
        await fill(page.locator('.parameters input'),'3.5');
        assert.deepEqual((await download()).emitters.map(e=>e.duration),[3.5,3.5]);
        const ready=page.waitForEvent('download');
        await el('pack').click();
        const bytes=await readFile(await (await ready).path());
        assert.ok(bytes.includes(Buffer.from('assets/lfx_lab/lumenfx/effects/loom.json')));
        assert.ok(bytes.includes(Buffer.from('distance_spacing')));
        await el('formats').locator('summary').click();
        assert.equal((await download('capabilities')).stages.length,14);
        await capture('stage-menu');
        await choose('smoke');
        assert.equal((await download()).emitters[0].gpu_physics.resolution,64);
        assert.match(await el('report').textContent(),/0.92 \/ 128 MiB/);
        console.log(browser.version(),'domain palette, grouped period override, 14-stage export, ZIP and volume budget passed');
    }
    if(!only||only==='groups') {
        if(!only)await choose('boids');
        const before=await download();
        await title('flock').click();
        for(const name of ['shine','glow'])await title(name).click({modifiers:['Shift']});
        assert.equal(await page.locator('.card.selected').count(),3);
        await el('branch-name').fill('Movement');
        await el('collapse').click();
        assert.equal(await page.locator('.branch').count(),1);
        assert.deepEqual(await download(),before);
        await el('undo').click();
        assert.equal(await page.locator('.card.selected').count(),3);
        await el('redo').click();
        assert.equal(await page.locator('.branch.selected').count(),1);
        await page.keyboard.press('Control+d');
        assert.equal(await page.locator('.branch').count(),2);
        await page.keyboard.press('Control+z');
        assert.equal(await page.locator('.branch').count(),1);
        await el('detach').click();
        assert.equal(await page.locator('.card.selected').count(),3);
        assert.deepEqual(await download(),before);
        console.log(browser.version(),'multi-select, collapse, selection-aware undo/redo, duplicate, detach and output equality passed');
    }
    if(!only||only==='library') {
        await choose('duet');
        await page.locator('#definition > select').selectOption('beat');
        const repeat=page.locator('#definition label').filter({hasText:'repeat'}).locator('input');
        await fill(repeat,'3');
        assert.deepEqual((await download()).emitters.map(e=>e.bursts.length),[3,3]);
        const fragment=await download('module');
        assert.equal(fragment.output,'fire');
        const instance=page.locator('#properties > label').filter({hasText:'@speed'}).locator('input');
        await fill(instance,'2');
        assert.deepEqual((await download()).emitters.map(e=>e.bursts.at(-1).time),[.5,.625]);
        await el('definition').scrollIntoViewIfNeeded();
        await capture('duet');
        await el('file').setInputFiles({name:'chorus.lfxmodule',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(fragment))});
        await page.waitForFunction(()=>document.querySelectorAll('.branch').length===3);
        assert.ok(await el('compile').isDisabled());
        await title('lead').locator('..').locator('.out').click();
        await page.locator('.branch.selected [data-port="launch"]').click();
        assert.equal(await el('compile').isDisabled(),false);
        assert.equal((await download('save')).modules.chorus.output,'fire');
        console.log(browser.version(),'shared definition edit, local argument, module export/import and explicit reconnect passed');
    }
    if(!only||only==='keys') {
        await choose('chime');
        await page.locator('.key-fields .key-choice').selectOption('1');
        await fill(field('time'),'0.4');
        await fill(field('value'),'0.7');
        await page.locator('.key-fields button').filter({hasText:'全段平滑'}).click();
        assert.equal(await page.locator('.interpolation').inputValue(),'cubic');
        await fill(field('leave'),'-0.15');
        const point=(await download('save')).nodes[0].in.envelope[1];
        assert.deepEqual(point,{time:.4,value:.7,interpolation:'cubic',arrive:0,leave:-.15});
        await page.locator('.key-fields').scrollIntoViewIfNeeded();
        await capture('curve-precise');
        await title('fade').click();
        await page.locator('.key-choice').selectOption('1');
        await fill(field('0'),'2.5');
        await fill(field('3'),'0.125');
        const stop=(await download('save')).nodes.find(n=>n.id==='fade').in.stops[1];
        assert.deepEqual(stop.color,[2.5,.96,1,.125]);
        await el('undo').click();
        assert.equal(await field('3').inputValue(),'1');
        assert.equal(await field('0').inputValue(),'2.5');
        await page.locator('.key-fields').scrollIntoViewIfNeeded();
        await capture('gradient-precise');
        console.log(browser.version(),'precise time and value, monotone smoothing, tangent, HDR RGB and alpha undo passed');
    }
    assert.deepEqual(errors,[]);
} finally {
    await browser?.close();
    server.kill();
}
