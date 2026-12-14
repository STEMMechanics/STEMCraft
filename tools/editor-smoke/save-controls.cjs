const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');

const assets = path.resolve(__dirname, '../../plugin/src/main/resources/www/assets');
const shell = `<!doctype html><html><head><link rel="stylesheet" href="/assets/editor.css"></head>
<body data-editor-preview="true" data-editor-version="fixture">
<aside id="editorSidebar"><nav id="moduleNav"><div id="moduleNavGroups"></div></nav></aside>
<button id="sidebarToggle"></button><button id="sidebarClose"></button><button id="sidebarRailToggle"><svg><path/></svg></button>
<div id="sidebarBackdrop"></div><div id="topbarActions"></div><div id="topbarBack"></div>
<h1 id="pageTitle"></h1><main id="workspace"></main>
<div id="editorToasts" class="editor-toasts"></div><div id="editorToastStatus"></div><div id="editorToastAlert"></div>
<dialog id="editor-dialog"></dialog><script defer src="/assets/rules-editor.js"></script><script defer src="/assets/editor.js"></script></body></html>`;

const field = {name:'title', label:'Title', type:'text', value:'Example'};
const save = {type:'request', id:'save-settings', endpoint:'save', label:'Save settings', result:{refresh:false}};
const form = (id, attributes, fields, actions) => ({type:'form', properties:{id, fields, actions, ...attributes}});
const modes = {
    mobs: () => ({components:[form('settings', {}, [field], [save]),
        form('simulation', {}, [], [{type:'request',id:'simulate',endpoint:'test',label:'Test now',result:{refresh:false}}])]}),
    worlds: () => ({components:[form('settings', {changedFieldsOnly:true}, [field], [save])]}),
    quests: () => ({state:{title:'Example'}, components:[form('settings', {submitState:true}, [field], [save])]})
};
let writes = 0, nextError = false;
const respond = (res, json, code=200) => { res.writeHead(code,{'content-type':'application/json','X-STEMCraft-Editor-Version':'fixture'}); res.end(JSON.stringify(json)); };
const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/editor') return res.end(shell);
    if (url.pathname.startsWith('/assets/')) {
        const file = url.pathname.slice('/assets/'.length);
        if (['editor.css','editor.js','rules-editor.js'].includes(file)) {
            res.setHeader('content-type', file.endsWith('.js') ? 'application/javascript' : 'text/css');
            return res.end(fs.readFileSync(path.join(assets, file)));
        }
    }
    const [, , , id, action] = url.pathname.split('/');
    if (url.pathname.endsWith('/modules')) return respond(res, Object.keys(modes).map(id => ({id,title:id})));
    if (action === 'view' && modes[id]) return respond(res,{title:id,writable:true,...modes[id]()});
    if (action === 'save') {
        writes++;
        if (nextError) { nextError = false; return respond(res,{message:'Could not save.'},503); }
        return respond(res,{});
    }
    if (action === 'test') return respond(res,{message:'Simulation complete.'});
    respond(res,{message:'Unknown route '+url.pathname},404);
});

(async () => {
    await new Promise(resolve => server.listen(0,'127.0.0.1',resolve));
    let browser;
    try {
        browser = await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE,headless:true,args:['--no-sandbox']});
        const page = await browser.newPage({viewport:{width:1280,height:800}});
        const errors = [];
        page.on('pageerror', error => errors.push(error.message));
        const base = 'http://127.0.0.1:'+server.address().port+'/editor?module=';
        for (const id of Object.keys(modes)) {
            await page.goto(base+id);
            const save = page.getByRole('button',{name:'Save settings'});
            const title = page.getByLabel('Title',{exact:true});
            const stack = page.locator('#editorToasts');
            await save.waitFor();
            assert.equal(await save.isDisabled(),true,id+' starts clean');
            assert.equal(await stack.isVisible(),false);
            if (id === 'mobs') assert.equal(await page.getByRole('button',{name:'Test now'}).isEnabled(),true);
            await title.fill('Changed');
            assert.equal(await save.isEnabled(),true,id+' can save an edit');
            await title.fill('Example');
            assert.equal(await save.isDisabled(),true,id+' detects a reverted edit');
            await title.fill('Changed');
            const previous = writes;
            nextError = true;
            await save.click();
            await stack.getByText('Could not save.').waitFor();
            assert.equal(await save.isEnabled(),true,id+' can retry a failed save');
            await save.click();
            const toast = stack.locator('[data-tone=success]');
            await toast.getByText('Saved.').waitFor();
            assert.equal(writes,previous+2);
            assert.equal(await save.isDisabled(),true,id+' is clean after success');
            for (const width of [1280, 320]) {
                await page.setViewportSize({width,height:800});
                const box = await stack.boundingBox();
                assert.ok(Math.abs(box.x+box.width/2-width/2)<1,'centred at '+width);
                assert.ok(box.y>=0 && box.y<30,'top inset at '+width);
                assert.ok(box.x>=0 && box.x+box.width<=width,'fits viewport at '+width);
            }
        }
        assert.deepEqual(errors,[]);
        console.log('PASS: save state, retry and viewport-centred notifications.');
    } finally {
        await browser?.close();
        server.close();
    }
})().catch(error=>{console.error(error);process.exitCode=1;});
