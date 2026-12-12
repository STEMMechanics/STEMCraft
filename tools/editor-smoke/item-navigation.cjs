const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
const assets = path.resolve(__dirname,'../../plugin/src/main/resources/www/assets');
const shell = `<!doctype html><body data-editor-version="test">
<aside id="editorSidebar"><nav id="moduleNav"><div id="moduleNavGroups"></div></nav></aside>
<button id="sidebarToggle"></button><button id="sidebarClose"></button><button id="sidebarRailToggle"><svg><path/></svg></button>
<div id="sidebarBackdrop"></div><div id="topbarBack"></div><div id="topbarActions"></div><h1 id="pageTitle"></h1>
<div id="editorToasts"></div><div id="editorToastStatus"></div><div id="editorToastAlert"></div>
<main id="workspace"></main><dialog id="editor-dialog" aria-labelledby="editor-dialog-title"></dialog>
<link rel="stylesheet" href="/assets/editor.css">
<script defer src="/assets/rules-editor.js"></script><script defer src="/assets/editor.js"></script></body>`;
const nav = (id,label,query={}) => ({id,label,query,type:'navigate'});
const itemForm = (title,payload) => ({id:title,type:'dialog',endpoint:'create',method:'POST',payload,dialog:{
  title,submitLabel:'Create item',columns:1,fields:[{name:'name',label:'Item name',type:'text',required:true,
    value:payload.starter ? 'Speed Potion' : ''}]
}});
const create = pack => ({id:'new-item',label:'New item',variant:'primary',type:'starter-picker',result:{starters:[
  {title:'Blank item',description:'From scratch',icon:'cube',action:itemForm('New custom item',pack ? {pack} : {})},
  {title:'Speed Potion',description:'Move faster',icon:'potion',action:itemForm('Make a Speed Potion',{...(pack ? {pack} : {}),starter:'speed'})}
]}});
(async()=>{
 const browser = await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,headless:true,args:['--no-sandbox']});
 try {
  const page=await browser.newPage({viewport:{width:1000,height:760}});
  const errors=[], creates=[];
  page.on('pageerror',error=>errors.push(error.message));
  await page.route('http://editor.test/**', route=>{
    const url=new URL(route.request().url()), pathname=url.pathname;
    if (pathname==='/editor') return route.fulfill({body:shell,contentType:'text/html'});
    if (pathname.startsWith('/assets/')) return route.fulfill({path:path.join(assets,pathname.slice(8))});
    if (pathname.endsWith('/modules')) return route.fulfill({json:[{id:'items',title:'Items'}]});
    const pack=url.searchParams.get('pack');
    if (pathname.endsWith('/create')) {
      creates.push(route.request().postDataJSON());
      return route.fulfill({json:{message:'Created.',editorQuery:{item:'speed-potion',pack:creates.at(-1).pack}}});
    }
    const item=url.searchParams.get('item');
    if(item) return route.fulfill({json:{title:'Custom item',components:[],topbarActions:[
      nav('back-to-items',pack ? 'Back to items in Crazy Bread' : 'Back to all items',pack ? {pack} : {})
    ]}});
    return route.fulfill({json:{title:pack?'Pack: Crazy Bread':'Items',components:[{type:'panel',properties:{
      title:pack?'Items in this pack':'Custom items',children:[{type:'empty',properties:{text:'No custom items yet.'}}]
    }}],topbarActions:[...(pack ? [nav('all-items','All items')] : []),create(pack)]}});
  });
  await page.goto('http://editor.test/editor?module=items&pack=crazy-bread&item=crazy-bread');
  await page.getByRole('button',{name:'Back to items in Crazy Bread'}).click();
  await page.getByRole('heading',{name:'Pack: Crazy Bread',exact:true}).waitFor();
  assert.equal(await page.getByRole('button',{name:/Speed Potion/}).count(),0);
  await page.getByRole('button',{name:'New item'}).click();
  const picker=page.getByRole('dialog',{name:'New item',exact:true});
  await picker.getByRole('button',{name:/Speed Potion/}).click();
  const template=page.getByRole('dialog',{name:'Make a Speed Potion'});
  assert.equal(await template.getByLabel('Item name').inputValue(),'Speed Potion');
  await template.getByRole('button',{name:'Create item'}).click();
  await page.getByRole('button',{name:'Back to items in Crazy Bread'}).click();
  assert.deepEqual(creates,[{pack:'crazy-bread',starter:'speed',name:'Speed Potion'}]);
  await page.getByRole('button',{name:'All items',exact:true}).click();
  await page.getByRole('heading',{name:'Items',exact:true}).waitFor();
  assert.equal(new URL(page.url()).searchParams.has('pack'),false);
  await page.getByRole('button',{name:'New item'}).click();
  await picker.getByRole('button',{name:/Blank item/}).click();
  const blank=page.getByRole('dialog',{name:'New custom item'});
  assert.equal(await blank.getByLabel('Item name').inputValue(),'');
  await blank.getByRole('button',{name:'Cancel'}).click();
  await blank.waitFor({state:'hidden'});
  assert.deepEqual(errors,[]);
  console.log('Item Back, All items, and the blank/template picker passed.');
 }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
