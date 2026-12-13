const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,headless:true,args:['--no-sandbox']});
  try{
    const page=await browser.newPage();
    await page.setContent('<main style="width:1000px"></main>');
    const assets=path.resolve(__dirname,'../../plugin/src/main/resources/www/assets');
    for(const asset of ['vendor/blockly/blockly_compressed.js','vendor/blockly/en.js','rules-editor.js'])
      await page.addScriptTag({path:path.join(assets,asset)});
    const result=await page.evaluate(()=>{
      let i=0;
      const esc=value=>String(value).replace(/&/g,'&amp;').replace(/"/g,'&quot;').replace(/</g,'&lt;');
      const editor=STEMCraftRulesEditor({esc,iconSvg:()=>'',updateMessage:'',nextId:()=>++i});
      const spec=[{id:'mob-hurt',label:'When this mob takes damage',category:'event',contexts:['ATTACHED_ROOT'],children:'DAMAGE',
        'event-values':{mob:'Mob',damager:'Attacker',damage:'Damage'},fields:[]},
        {id:'heal',label:'heal',category:'target',contexts:['DAMAGE'],children:'',fields:[
          {id:'hearts',kind:'number-value',initial:1},{id:'who',kind:'heal-target',initial:'current'}]}];
      const program=[{type:'attached-events',children:[{type:'mob-hurt',children:[
        {type:'heal',hearts:{reporter:'damage'},who:'mob'},{type:'heal',hearts:1,who:'damager'}
      ]}]}];
      document.querySelector('main').innerHTML=editor.render({attributes:{
        '$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(spec)
      }},program,' name="rules"','');
      const root=document.querySelector('[data-rule-list]');
      editor.bind(root);
      const w=Blockly.getMainWorkspace(), input=root.querySelector('[name=rules]');
      if(!w) throw Error(root.innerText);
      const first=w.getTopBlocks(false)[0].getInputTargetBlock('DO');
      const second=first.getNextBlock();
      const error=input.ruleSync();
      const healthy=JSON.parse(input.value);
      const target=first.getInputTargetBlock('PLAYER');
      Blockly.serialization.blocks.append(Blockly.serialization.blocks.save(first.getRootBlock()),w);
      target.dispose(false);
      const saveError=input.ruleSync();
      const saved=JSON.parse(input.value);
      const marker=first.getRootBlock().getSvgRoot().classList.contains('stem-draft-event');
      const reason=first.getRootBlock().stemDraftWarning;
      w.dispose();
      document.querySelector('main').innerHTML=editor.render({attributes:{
        '$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(spec)
      }},saved,' name="rules"','');
      const reopened=document.querySelector('[data-rule-list]');
      editor.bind(reopened);
      const recovered=Blockly.getMainWorkspace().getTopBlocks(false).find(hat=>hat.stemDraftWarning);
      if (recovered.getTooltip() !== reason) throw Error('The warning did not become hover help');
      return {error, targets:healthy[0].children[0].children.map(row=>row.who), amount:healthy[0].children[0].children[0].hearts,
        saveError, marker, reason, onlyHealthyRuns:saved[0].children.length===1,
        draftHasHat:saved[0]['editor-layout'].drafts.some(row=>row.block.type==='mob-hurt')};
    });
    const badge=page.locator('.stem-draft-event > .blocklyWarningIcon');
    await badge.hover();
    const tip=page.locator('.blocklyTooltipDiv');
    await tip.waitFor({state:'visible'});
    assert.match((await tip.innerText()).replace(/\s+/g,' '),/This event won’t run/);
    await page.mouse.move(5,5);
    await tip.waitFor({state:'hidden'});
    const repaired=await page.evaluate(()=>{
      const reopened=document.querySelector('[data-rule-list]');
      const recovered=Blockly.getMainWorkspace().getTopBlocks(false).find(hat=>hat.stemDraftWarning);
      const ready=Blockly.getMainWorkspace().getTopBlocks(false).find(hat=>hat!==recovered);
      const targetType=ready.getInputTargetBlock('DO').getInputTargetBlock('PLAYER').type;
      const recipient=Blockly.getMainWorkspace().newBlock(targetType);
      recipient.initSvg();
      recovered.getInputTargetBlock('DO').getInput('PLAYER').connection.connect(recipient.outputConnection);
      const fixedInput=reopened.querySelector('[name=rules]');
      const fixedError=fixedInput.ruleSync(), fixed=JSON.parse(fixedInput.value)[0];
      return {fixedError, fixedCount:fixed.children.length, fixedWarning:recovered.stemDraftWarning,
        fixedTooltip:recovered.getTooltip()};
    });
    assert.equal(result.error,'');
    assert.deepEqual(result.targets,['mob','damager']);
    assert.deepEqual(result.amount,{reporter:'damage'});
    assert.equal(result.saveError,'');
    assert.equal(result.marker,true);
    assert.match(result.reason,/This event won’t run/);
    assert.equal(result.onlyHealthyRuns,true);
    assert.equal(result.draftHasHat,true);
    assert.equal(repaired.fixedError,'');
    assert.equal(repaired.fixedCount,2);
    assert.equal(repaired.fixedWarning,null);
    assert.ok(!repaired.fixedTooltip?.includes('This event won’t run'));
    console.log('Mob healing round-trips; an incomplete hat shows its warning on hover, saves as a draft, and runs again after repair.');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
