const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const assets = path.resolve(__dirname,'../../plugin/src/main/resources/www/assets')+'/';
const shell = `<!doctype html><body data-editor-version="fixture">
  <aside id="editorSidebar"><nav id="moduleNav"><div id="moduleNavGroups"></div></nav></aside>
  <button id="sidebarToggle"></button><button id="sidebarClose"></button><button id="sidebarRailToggle"><svg><path/></svg></button>
  <div id="sidebarBackdrop"></div><div id="topbarActions"></div><div id="topbarBack"></div>
  <h1 id="pageTitle"></h1><main id="workspace" style="width:1000px"></main>
  <div id="editorToasts"></div><div id="editorToastStatus"></div><div id="editorToastAlert"></div>
  <dialog id="editor-dialog" aria-labelledby="editor-dialog-title"></dialog>
  <link rel="stylesheet" href="/assets/editor.css">
  <link rel="stylesheet" href="/assets/site.css">
  <link rel="stylesheet" href="/assets/rules-editor.css">
  <script defer src="/assets/vendor/blockly/blockly_compressed.js"></script>
  <script defer src="/assets/vendor/blockly/en.js"></script>
  <script defer src="/assets/rules-editor.js"></script>
  <script defer src="/assets/editor.js"></script>
</body>`;
let revision=1, storedName='Cloud Boots', storedRule=[{type:'attached-events',children:[
  {type:'armour-worn',children:[{type:'say',message:'hello'}]}
]}], state='available', saveRequests=[], rejectNext=false;
const ruleSpec=[
  {id:'armour-worn',label:'wears this armour',category:'event',contexts:['ATTACHED_ROOT'],children:'WORN',
    'event-values':{player:'player'},'event-heading':['While','{player}','wears this armour'],fields:[]},
  {id:'set-variable',label:'set variable',category:'variable',contexts:['WORN'],children:'',fields:[
    {id:'name',kind:'variable-name'},{id:'value',kind:'variable-value'}]},
  {id:'say',label:'say',category:'action',contexts:['WORN'],children:'',fields:[{id:'message',kind:'say-value'}]}
];
const field = (name,type,value,attributes={})=>({name,type,value,label:name,attributes,options:[]});
const newItemAction={id:'new-item',type:'dialog',label:'New item',variant:'primary',endpoint:'create',dialog:{
  title:'New custom item',submitLabel:'Create item',columns:1,fields:[
    {...field('name','text',''),label:'Item name'},
    {...field('project','select','new'),label:'Save to',
      options:[{value:'new',label:'A new pack'},{value:'existing',label:'An existing pack'}]},
    {...field('pack-name','text','',{'$when-field':'project','$when-values':'new',maxlength:'60'}),label:'New pack name'}
  ]
}};
const buildView=()=>({title:storedName,writable:true,topbarActions:[newItemAction],state:{itemLease:{id:'cloud-boots',status:state},itemDraft:{scope:'test-slot',revision:String(revision)}},components:[
  {type:'form',properties:{id:'item-form',payloadField:'fields',changedFieldsOnly:true,fields:[field('name','text',storedName),field('rule','rule-list',JSON.stringify(storedRule),{
    '$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(ruleSpec)
  })],actions:[{id:'save',type:'request',label:'Save item',variant:'primary',endpoint:'save',method:'POST',payload:{id:'cloud-boots',revision:String(revision)}}]}}
]});
const json=(r,data,code=200)=>{r.writeHead(code,{'content-type':'application/json'});r.end(JSON.stringify(data));};
const server=http.createServer(async (req,res)=>{
  const url=new URL(req.url,'http://localhost');
  if (url.pathname==='/editor') return res.end(shell);
  if (url.pathname.startsWith('/assets/')) {
    const name=url.pathname.slice('/assets/'.length);
    try {return res.end(fs.readFileSync(assets+name));} catch {res.writeHead(404);return res.end();}
  }
  const ep=url.pathname.split('/').at(-1);
  if(ep==='modules')return json(res,[{id:'items',title:'Items'}]);
  if(ep==='view')return json(res,buildView());
  if(ep==='revision')return json(res,{revision:String(revision)});
  if(ep==='lease') {
    const op=url.searchParams.get('op');
    if(op==='release'){state='available';return json(res,{released:true});}
    if(op==='acquire'){state='owned';return json(res,{token:'lease-token'});}
    return json(res,{status:state});
  }
  if(ep==='save'){
    const body=JSON.parse(await new Promise(resolve=>{let text='';req.on('data',b=>text+=b);req.on('end',()=>resolve(text));}));
    saveRequests.push(body);
    if(rejectNext || body.revision!==String(revision)){rejectNext=false;return json(res,{message:'This item changed elsewhere. Reload it before saving.'},409);}
    assert.equal(req.headers['x-stemcraft-item-lease'],'lease-token');
    if(body.fields.name) storedName=body.fields.name;
    if(body.fields.rule) storedRule=body.fields.rule;
    state='available'; revision++;
    return json(res,{message:'Saved',revision:String(revision),success:true});
  }
  res.writeHead(404);res.end();
});
(async()=>{
await new Promise(r=>server.listen(0,'127.0.0.1',r));
const browser=await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,headless:true,args:['--no-sandbox']});
const page=await browser.newPage({viewport:{width:1440,height:900}});
const errors=[];
page.on('pageerror',error=>errors.push(error.message));
try{
  await page.goto('http://127.0.0.1:'+server.address().port+'/editor?module=items&item=cloud-boots');
  const form=page.locator('#item-form'), name=form.locator('[name=name]'), save=form.getByRole('button',{name:'Save item'});
  await page.locator('.blocklyToolboxCategory').filter({hasText:'Variables'}).click();
  const makeVariable=page.locator('.stem-make-variable');
  assert.match(await makeVariable.textContent(),/Make a variable/);
  await makeVariable.click();
  const variable=page.getByRole('dialog',{name:'Make a variable'});
  const variableName=variable.getByLabel('Variable name');
  await variable.waitFor();
  assert.ok(await variableName.evaluate(node=>node===document.activeElement));
  assert.equal(await page.evaluate(()=>getComputedStyle(document.documentElement).overflow),'hidden');
  await variableName.fill('1-no');
  await variableName.press('Enter');
  assert.match(await variable.getByRole('alert').innerText(),/letter/i);
  await variableName.fill('cloud-spot');
  await variable.getByRole('button',{name:'Create variable'}).click();
  await variable.waitFor({state:'hidden'});
  assert.deepEqual(await page.evaluate(()=>document.querySelector('[name=rule]').ruleDraftSnapshot().variables),['cloud-spot']);
  await makeVariable.click();
  await variableName.fill('cloud-spot');
  await variableName.press('Enter');
  assert.match(await variable.getByRole('alert').innerText(),/already exists/);
  await variableName.press('Escape');
  await variable.waitFor({state:'hidden'});
  await name.fill('Draft boots');
  const edited=await page.evaluate(()=>{
    const B=Blockly, w=B.getMainWorkspace(), input=document.querySelector('[name=rule]');
    const hat=w.getTopBlocks(false)[0];
    hat.moveBy(145,85);
    const loose=hat.getInputTargetBlock('DO');
    loose.unplug();loose.moveBy(620,120);
    B.serialization.workspaceComments.append({x:311,y:383,width:180,height:105,text:'keep this note',collapsed:false},w);
    w.setScale(1.2);w.scroll(-140,-220);
    input.dispatchEvent(new Event('stemcraft:script-edit',{bubbles:true}));
    return input.ruleDraftSnapshot();
  });
  await page.waitForFunction(()=>Object.keys(sessionStorage).some(x=>x.startsWith('stemcraft-item-draft-v1:')));
  await page.reload();
  await page.waitForFunction(()=>document.querySelector('[name=name]')?.value==='Draft boots');
  await page.waitForFunction(()=>Blockly.getMainWorkspace()?.scale===1.2);
  const reopened=await page.evaluate(()=>document.querySelector("[name=rule]").ruleDraftSnapshot());
  assert.deepEqual(reopened.blocks,edited.blocks);assert.deepEqual(reopened.notes,edited.notes);
  assert.ok(Math.abs(reopened.viewport.x-edited.viewport.x)<.01 && Math.abs(reopened.viewport.y-edited.viewport.y)<.01);
  await page.evaluate(()=>{window.beforeSave=Blockly.getMainWorkspace();window.formBeforeSave=document.querySelector('#item-form');});
  await save.click();
  await page.waitForFunction(()=>document.querySelector('#editorToasts')?.textContent.includes('Saved.'));
  assert.equal(saveRequests.length,1);
  assert.equal(saveRequests[0].revision,'1');
  assert.equal(saveRequests[0].fields.rule[0]['editor-layout'].drafts.length,2); // Detached say and its now-empty hat.
  await page.waitForTimeout(2300); // Poll must not rebuild the workspace after our own save.
  assert.ok(await page.evaluate(()=>window.beforeSave===Blockly.getMainWorkspace()&&window.formBeforeSave===document.querySelector('#item-form')));
  assert.equal(await page.evaluate(()=>sessionStorage.length),0);
  await name.fill('Second save');
  const secondSave=page.waitForResponse(r=>r.url().endsWith('/save') && r.ok());
  await save.click();
  await secondSave;
  await page.waitForFunction(()=>sessionStorage.length===0);
  assert.equal(saveRequests[1].revision,'2');
  rejectNext=true;
  await name.fill('Keep my edits');
  await save.click();
  await page.waitForFunction(()=>document.querySelector('#editorToasts')?.textContent.includes('unsaved edits'));
  assert.equal(await name.inputValue(),'Keep my edits');
  revision++; storedName='Someone else’s version';
  await page.reload();
  await page.getByRole('button',{name:'View draft'}).click();
  assert.equal(await name.inputValue(),'Keep my edits');
  assert.equal(await save.isDisabled(),true);
  assert.equal(saveRequests.length,3); // Stale recovery does not write.
  await page.getByRole('button',{name:'New item'}).click();
  const dialog=page.getByRole('dialog',{name:'New custom item'});
  const newName=dialog.getByLabel('Item name'), pack=dialog.getByLabel('New pack name');
  await newName.fill('Crazy Bread');
  assert.equal(await pack.inputValue(),'');
  await newName.press('Tab');
  assert.equal(await pack.inputValue(),'Crazy Bread');
  await dialog.getByLabel('Save to').selectOption('existing');
  await newName.fill('Magic Bread');
  await newName.press('Tab');
  assert.equal(await pack.isDisabled(),true);
  assert.equal(await pack.inputValue(),'Crazy Bread');
  await dialog.getByLabel('Save to').selectOption('new');
  assert.equal(await pack.inputValue(),'Magic Bread');
  await pack.fill('My Workshop');
  await newName.fill('Glow Bread');
  await newName.press('Tab');
  assert.equal(await pack.inputValue(),'My Workshop');
  await dialog.getByRole('button',{name:'Cancel'}).click();
  assert.deepEqual(errors,[]);
  console.log('Full item editor: reload restores draft and viewport; save preserves DOM and renews revision; rejected/stale drafts remain recoverable.');
}finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(error=>{console.error(error);process.exitCode=1;});
