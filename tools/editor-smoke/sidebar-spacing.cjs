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
    <div class="sidebar-tools"><button id="sidebarRailToggle"><svg><path/></svg></button><button class="sidebar-close" id="sidebarClose"></button></div>
  </aside>
  <div id="sidebarBackdrop"></div>
  <main class="main"><div id="topbarActions"></div><div id="topbarBack"></div>
    <h1 id="pageTitle"></h1><div id="editorToasts"></div><div id="editorToastStatus"></div><div id="editorToastAlert"></div><section id="workspace"></section>
  </main>
  <button id="sidebarToggle"></button>
</div><script defer src="/assets/rules-editor.js"></script>
<script defer src="/assets/editor.js"></script></body></html>`;
const modules = [
  {id:'items',title:'Items'}, {id:'worlds',title:'Worlds'},
  {id:'agriculture',title:'Farming & Gathering'}, {id:'minigames',title:'Minigames'}
];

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
    console.log('Farming & Gathering row retains the same height as its neighbours throughout sidebar transitions.');
  } finally {
    await browser.close();
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
