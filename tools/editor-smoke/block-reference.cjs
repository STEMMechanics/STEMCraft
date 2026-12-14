const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const assets = path.resolve(__dirname,'../../plugin/src/main/resources/www/assets');
const item = {
  '$root-type':'item-events','$root-context':'ITEM_EVENT','$item-use-editor':'true',
  '$catalogue':JSON.stringify([
    {id:'item-use',label:'When player uses this item',category:'event',contexts:['ITEM_EVENT'],children:'item-use',
      'event-values':{player:'player'},fields:[]},
    {id:'wait',label:'wait',category:'control',contexts:['item-use'],fields:[
      {id:'amount',kind:'number-value',initial:1},
      {id:'unit',kind:'choice',initial:'seconds',choices:['seconds','ticks']}
    ],'context-warning':'Use Wait under When player uses this item.'}
  ])
};
const armour = process.env.ARMOUR_ATTRIBUTES ? JSON.parse(fs.readFileSync(process.env.ARMOUR_ATTRIBUTES,'utf8')) : {
  '$root-type':'attached-events','$root-context':'ATTACH',
  '$catalogue':JSON.stringify([
    {id:'armour-hurt',label:'When player is hurt in this armour',category:'event',
      contexts:['ATTACH'],children:'DAMAGE',fields:[],'event-values':{player:'player',damage:'damage'}},
    {id:'armour-walk',label:'When player walks in this armour',category:'event',
      contexts:['ATTACH'],children:'WALK',fields:[],'event-values':{player:'player'}},
    {...JSON.parse(item.$catalogue).find(block=>block.id==='wait'),
      contexts:['WALK','TIMER'],'context-warning':'Use Wait under a walk or wear event.'}
  ])
};
const profiles = {'Custom item use & holding':item,'Armour':armour};
const scripts = ['vendor/blockly/blockly_compressed.js','vendor/blockly/en.js','rules-editor.js'];
const load = files => files.map(file=>'<script defer src="/assets/'+file+'"></script>').join('');
const fixture = '<main id="block-reference" data-profiles="'+JSON.stringify(profiles).replaceAll('&','&amp;').replaceAll('"','&quot;')+'">'+
    '<h1>Block reference</h1><div id="reference-filters"></div><p id="reference-status" role="status"></p>'+
    '<div id="reference-results"></div></main>'+load([...scripts,'block-reference.js']);
const html = process.env.REFERENCE_HTML ? fs.readFileSync(process.env.REFERENCE_HTML,'utf8') : fixture;

(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,args:['--no-sandbox']});
  try {
    const page = await browser.newPage({viewport:{width:1020,height:760}});
    const errors = [];
    browser.contexts()[0].on('console',message=>{if (message.type()==='error') console.error(message.text());});
    page.setDefaultTimeout(7000);
    page.on('pageerror',error=>errors.push(error.message));
    page.on('console',message=>{if(message.type()==='error') errors.push(message.text());});
    await page.context().route('http://reference.test/**', route => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname.startsWith('/assets/')) return route.fulfill({path:path.join(assets,pathname.slice(8))});
      if (pathname === '/editor/block-reference') return route.fulfill({body:html,contentType:'text/html'});
      return route.fulfill({body:'<link rel="stylesheet" href="/assets/site.css"><link rel="stylesheet" href="/assets/rules-editor.css"><main id="workspace"></main>'+
        load(scripts),contentType:'text/html'});
    });
    await page.goto('http://reference.test/editor');
    await page.evaluate(attributes => {
      const renderer = STEMCraftRulesEditor({esc:s=>String(s).replaceAll('&','&amp;').replaceAll('"','&quot;'),
        iconSvg:()=>'',nextId:()=>1});
      const root = document.querySelector('#workspace');
      root.innerHTML = renderer.render({attributes},[],'','');
      renderer.bind(root.firstElementChild);
    },item);
    const help = page.getByRole('link',{name:'Block reference (opens in a new tab)'});
    assert.equal(await help.getAttribute('target'),'_blank');
    assert.equal(await help.evaluate(node=>node.previousElementSibling.dataset.ruleAddNote),'');
    assert.equal(await help.evaluate(node=>node.nextElementSibling.dataset.ruleExpand),'');
    assert.equal(await help.evaluate(node=>getComputedStyle(node).color),
      await page.getByRole('button',{name:'Fullscreen'}).evaluate(node=>getComputedStyle(node).color));
    await page.locator('.blocklyToolboxCategory').filter({hasText:/^Control$/}).click();
    const wait = await page.evaluate(() => {
      const flyout = Blockly.getMainWorkspace().getToolbox().getFlyout().getWorkspace();
      const block = flyout.getTopBlocks(false).find(block=>block.type.endsWith('_wait'));
      return block && {amount:block.getInputTargetBlock('NUMBER')?.getFieldValue('NUMBER'),unit:block.getFieldValue('unit')};
    });
    assert.deepEqual(wait,{amount:1,unit:'seconds'});
    const [reference] = await Promise.all([page.waitForEvent('popup'),help.click()]);
    reference.setDefaultTimeout(7000);
    reference.on('console',message=>{if(message.type()==='error') errors.push(message.text());});
    await reference.getByRole('searchbox',{name:'Find a block'}).waitFor().catch(async error=>{throw Error(await reference.locator('body').innerText(),{cause:error});});
    assert.equal(await reference.locator('[role=alert]').count(),0,await reference.locator('[role=alert]').allTextContents());
    assert.ok(await reference.getByRole('row').count() > (process.env.REFERENCE_HTML ? 130 : 10));
    await reference.getByRole('searchbox',{name:'Find a block'}).fill('wait');
    const waitRow = reference.getByRole('row').filter({has:reference.getByRole('rowheader',{name:/^wait/i})});
    await waitRow.first().waitFor();
    assert.match(await waitRow.first().innerText(),/Pauses this stack/);
    assert.match(await waitRow.first().innerText(),/Number/);
    assert.match(await waitRow.first().innerText(),/No value/);
    const preview = waitRow.first().locator('svg.reference-block-preview');
    await preview.waitFor();
    assert.deepEqual(await preview.evaluate(svg => ({
      coloured: [...svg.querySelectorAll('.blocklyPath')].some(path=>path.getAttribute('fill')==='#ffab19'),
      shadow: [...svg.querySelectorAll('text')].some(text=>text.textContent==='1'),
      width: svg.getBoundingClientRect().width > 80,
      themed: svg.classList.contains('stemcraft_scratch-theme'),
      tabbable: svg.querySelectorAll('[tabindex]').length
    })),{coloured:true,shadow:true,width:true,themed:true,tabbable:0});
    await reference.getByRole('combobox',{name:'Editor',exact:true}).selectOption('Armour');
    assert.equal(await reference.getByText('Looking for Wait?',{exact:false}).count(),0);
    const cells = waitRow.getByRole('cell');
    assert.match(await cells.first().innerText(),/Pauses this stack.*60 seconds/s);
    assert.match(await cells.first().locator('.reference-limit').innerText(),/walk or wear event/i);
    assert.equal(await cells.last().innerText(),'Armour');
    await reference.getByRole('searchbox',{name:'Find a block'}).fill('walk or wear');
    await waitRow.waitFor();
    await page.reload();
    await page.evaluate(attributes => {
      const renderer = STEMCraftRulesEditor({esc:s=>String(s).replaceAll('&','&amp;').replaceAll('"','&quot;'),
        iconSvg:()=>'',nextId:()=>1});
      const root = document.querySelector('#workspace');
      root.innerHTML = renderer.render({attributes},[],'','');
      renderer.bind(root.firstElementChild);
    },armour);
    await page.locator('.blocklyToolboxCategory').filter({hasText:/^Control$/}).click();
    const armourWait = await page.evaluate(() => {
      const flyout = Blockly.getMainWorkspace().getToolbox().getFlyout().getWorkspace();
      const block = flyout.getTopBlocks(false).find(block=>block.type.endsWith('_wait'));
      return block && {amount:block.getInputTargetBlock('NUMBER')?.getFieldValue('NUMBER'),unit:block.getFieldValue('unit')};
    });
    assert.deepEqual(armourWait,{amount:1,unit:'seconds'});
    await reference.getByRole('searchbox',{name:'Find a block'}).fill('');
    await reference.getByRole('row').filter({hasText:/hurt.*armour/i}).first().waitFor();
    if (process.env.REFERENCE_HTML) {
      await reference.getByRole('combobox',{name:'Editor',exact:true}).selectOption('');
      await reference.getByRole('searchbox',{name:'Find a block'}).fill('sqrt');
      assert.match(await reference.getByRole('row').last().innerText(),/Number/);
    }
    assert.deepEqual(errors,[]);
    console.log('Wait appears with an editable one-second default. The help icon opens a searchable reference in a separate tab.');
  } finally {
    await browser.close();
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
