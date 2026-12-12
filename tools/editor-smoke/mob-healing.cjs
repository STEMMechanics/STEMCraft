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
      return {error, bothConnected:[first,second].every(b=>b.getInput('PLAYER').connection.isConnected()),
        targets:JSON.parse(input.value)[0].children[0].children.map(row=>row.who),
        amount:JSON.parse(input.value)[0].children[0].children[0].hearts};
    });
    assert.equal(result.error,'');
    assert.equal(result.bothConnected,true);
    assert.deepEqual(result.targets,['mob','damager']);
    assert.deepEqual(result.amount,{reporter:'damage'});
    console.log('Mob and attacker chips connect to Heal and round-trip.');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
