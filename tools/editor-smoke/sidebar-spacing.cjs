const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

const assets = path.resolve(__dirname,'../../plugin/src/main/resources/www/assets');
const shell = `<!doctype html><html><head>
  <link rel="stylesheet" href="/assets/editor.css">
  <link rel="stylesheet" href="/assets/site.css">
</head><body class="editor-page" data-editor-version="fixture"><div class="app editor-shell">
  <aside class="sidebar" id="editorSidebar">
    <div class="sidebar-brand"><a class="sidebar-logo-link"><img class="sidebar-logo" alt=""><img class="sidebar-square-logo" alt=""></a></div>
    <nav class="module-nav" id="moduleNav"><div class="module-nav-groups" id="moduleNavGroups"></div></nav>
    <div class="sidebar-tools"><button id="sidebarRailToggle"><svg><path/></svg></button><button class="sidebar-close" id="sidebarClose"></button><span class="sidebar-version">26.3-test</span></div>
  </aside>
  <div class="backdrop" id="sidebarBackdrop"></div>
  <main class="main"><div id="topbarActions"></div><div id="topbarBack"></div>
    <h1 id="pageTitle"></h1><div id="editorToasts"></div><div id="editorToastStatus"></div><div id="editorToastAlert"></div><section id="workspace"></section>
  </main>
  <div class="sidebar-mobile-tools"><button aria-label="Open editor menu" class="sidebar-toggle" id="sidebarToggle"></button></div>
</div><script defer src="/assets/rules-editor.js"></script>
<script defer src="/assets/editor.js"></script></body></html>`;
const modules = [
  {id:'items',title:'Items'}, {id:'worlds',title:'Worlds'},
  {id:'agriculture',title:'Farming & Gathering'}, {id:'minigames',title:'Minigames'},
  {id:'quests',title:'Quests'}, {id:'loot',title:'Loot'}, {id:'server',title:'Server settings'},
  {id:'extension',title:'Sample extension'}
];

const view = (agriculture, id=agriculture?'agriculture-entry':'minigame-settings', advanced=false) => {
  const linkedItem = agriculture ? {module:'items',parameter:'item',label:'Open custom item'} : null;
  const panel=(title,name,link)=>({type:'panel',properties:{title,children:[
    {type:'fields',properties:{fields:[{name,label:name,type:'text',value:'Fixture',link}]}}
  ]}});
  const save={id:'save',type:'request',label:agriculture?'Save changes':'Save settings',variant:'primary',endpoint:'save'};
  return {title:'Settings fixture',writable:true,components:[{type:'form',properties:{
    id,fields:[],actions:[save],
    secondaryActions:agriculture?[{id:'delete',type:'request',label:'Remove',variant:'danger',endpoint:'delete'}]:[],
    children:[{type:'tabs',properties:{active:'basic',tabs:[{id:'basic',label:'Basics'},{id:'extra',label:'Extras'}]}},panel('Basics','Seed',linkedItem),panel('Extras','Harvest',null),
      ...(advanced?[{type:'advanced',properties:{title:'More options',children:[panel('More','Option',null),panel('Extra','Setting',null)]}}]:[])]
  }}]};
};

(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,
    headless:true,args:['--no-sandbox']});
  try {
    const page = await browser.newPage({viewport:{width:1120,height:700}});
    await page.route('http://sidebar.test/**', route => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname === '/editor') return route.fulfill({body:shell,contentType:'text/html'});
      if (pathname.startsWith('/assets/')) return route.fulfill({path:path.join(assets,pathname.slice(8))});
      if (pathname === '/editor/api/modules') return route.fulfill({json:modules});
      if (pathname==='/editor/api/agriculture/view') return route.fulfill({json:view(true)});
      if (pathname==='/editor/api/minigames/view') return route.fulfill({json:view(false)});
      const formId = {'worlds':'world-settings','quests':'quest-editor','loot':'loot-config-editor',
        'server':'server-settings','extension':'arbitrary-extension-settings'}[pathname.split('/').at(-2)];
      if (formId) return route.fulfill({json:view(false,formId,true)});
      return route.fulfill({json:{title:'Fixture',components:[]}});
    });
    await page.goto('http://sidebar.test/editor');
    await page.getByRole('button',{name:'Farming & Gathering'}).waitFor();
    const logos = await page.evaluate(() => {
      const brand=document.querySelector('.sidebar-brand');
      const logo=document.querySelector('.sidebar-logo');
      const square=document.querySelector('.sidebar-square-logo');
      const state=()=>({margin:getComputedStyle(brand).margin,display:getComputedStyle(logo).display,
        position:getComputedStyle(logo).objectPosition,logoWidth:logo.offsetWidth,
        linkWidth:logo.parentElement.offsetWidth,square:getComputedStyle(square).display});
      const expanded=state();
      document.querySelector('#sidebarRailToggle').click();
      const collapsed=state();
      document.querySelector('#sidebarRailToggle').click();
      return {expanded,collapsed};
    });
    assert.deepEqual(logos.expanded,{margin:'0px',display:'block',position:'50% 50%',
      logoWidth:logos.expanded.linkWidth,linkWidth:logos.expanded.linkWidth,square:'none'});
    assert.equal(logos.collapsed.margin,'0px');
    assert.equal(logos.collapsed.display,'none');
    assert.equal(logos.collapsed.square,'block');
    const samples = await page.evaluate(async () => {
      const toggle=document.querySelector('#sidebarRailToggle');
      const farming=document.querySelector('[data-module=agriculture]');
      const nearby=['worlds','minigames'].map(id=>document.querySelector('[data-module='+id+']'));
      const values=[];
      const sample=()=>values.push({farm:farming.offsetHeight, neighbours:nearby.map(row=>row.offsetHeight)});
      sample();
      for (let state=0;state<4;state++) {
        toggle.click();
        for (let frame=0;frame<16;frame++) {
          await new Promise(requestAnimationFrame);
          sample();
        }
      }
      return values;
    });
    assert.ok(samples.length>30);
    assert.ok(samples.every(({farm,neighbours})=>farm===42 && neighbours.every(height=>height===farm)),
      JSON.stringify(samples.filter(({farm,neighbours})=>farm!==42 || neighbours.some(height=>height!==farm))));
    for (const [id,title] of [['agriculture','Farming & Gathering'],['minigames','Minigames']]) {
      const nav=page.getByRole('button',{name:title,exact:true});
      assert.equal(await nav.evaluate(node=>node.closest('.module-nav-section').querySelector('h2').textContent),'Create');
      await nav.click();
      const form=page.locator(id==='agriculture'?'#agriculture-entry':'#minigame-settings');
      await form.waitFor();
      const layout=await form.evaluate(form=>{
        const [first,second]=[...form.querySelectorAll('.webview-panel')].map(p=>p.getBoundingClientRect());
        const footer=form.querySelector('.card-actions').getBoundingClientRect();
        const save=form.querySelector('button[type=submit]').getBoundingClientRect();
        const remove=form.querySelector('.editor-form-secondary .danger')?.getBoundingClientRect();
        const link=form.querySelector('.field-record-link');
        return {id:form.id,justify:getComputedStyle(form.querySelector('.card-actions')).justifyContent,footerRight:footer.right,saveEdge:save.right,gap:second.top-first.bottom,saveRight:Math.abs(footer.right-save.right)<1,
          removeLeft:!remove || Math.abs(footer.left-remove.left)<1,linkStyled:!link ||
            (link.classList.contains('icon-button') && getComputedStyle(link).backgroundColor!=='rgb(20, 37, 58)')};
      });
      assert.ok(layout.gap>=10,JSON.stringify(layout));
      assert.ok(layout.saveRight && layout.removeLeft && layout.linkStyled,JSON.stringify(layout));
    }
    for (const [title,id] of [['Worlds','world-settings'],['Quests','quest-editor'],
      ['Loot','loot-config-editor'],['Server settings','server-settings'],['Sample extension','arbitrary-extension-settings']]) {
      await page.getByRole('button',{name:title,exact:true}).click();
      const form=page.locator('#'+id);
      await form.waitFor();
      const sectionGap=await form.evaluate(form=>{
        const [top,bottom]=[...form.querySelectorAll(':scope > .webview-panel')].map(panel=>panel.getBoundingClientRect());
        return bottom.top-top.bottom;
      });
      assert.ok(sectionGap>=10,id+': '+sectionGap);
      await form.getByRole('button',{name:'Advanced options'}).click();
      const dialog=page.getByRole('dialog',{name:'More options'});
      const dialogGap=await dialog.evaluate(dialog=>{
        const [top,bottom]=[...dialog.querySelectorAll('.webview-panel')].map(panel=>panel.getBoundingClientRect());
        return bottom.top-top.bottom;
      });
      assert.ok(dialogGap>=10,id+' advanced: '+dialogGap);
      await dialog.getByRole('button',{name:'Done'}).click();
    }
    const tabs=page.getByRole('tablist');
    const tabState=await tabs.evaluate(node=>{
      const [active,inactive]=node.querySelectorAll('[role=tab]');
      const a=getComputedStyle(active), b=getComputedStyle(inactive);
      return {active:a.borderBottomColor,inactive:b.borderBottomColor,border:a.borderTopWidth,overflow:getComputedStyle(node).overflowX};
    });
    assert.notEqual(tabState.active,tabState.inactive);
    assert.equal(tabState.border,'0px');
    assert.equal(tabState.overflow,'auto');
    await page.setViewportSize({width:390,height:844});
    assert.equal(await page.locator('.sidebar-mobile-tools .sidebar-version').count(),0);
    await page.getByRole('button',{name:'Show editor menu'}).click();
    await page.locator('#editorSidebar .sidebar-version').waitFor({state:'visible'});
    console.log('Sidebar logos, Create grouping, form spacing, themed field links and footer alignment passed.');
  } finally {
    await browser.close();
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
