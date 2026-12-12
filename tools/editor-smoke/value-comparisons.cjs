const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,
    headless:true,args:['--no-sandbox']});
  try {
    const page=await browser.newPage();
    const assets=path.resolve(__dirname,'../../plugin/src/main/resources/www/assets');
    await page.setContent('<main style="width:1000px"></main>');
    for (const asset of ['vendor/blockly/blockly_compressed.js','vendor/blockly/en.js','rules-editor.js'])
      await page.addScriptTag({path:path.join(assets,asset)});
    const result=await page.evaluate(()=>{
      let sequence=0;
      const esc=value=>String(value).replace(/&/g,'&amp;').replace(/"/g,'&quot;').replace(/</g,'&lt;');
      const editor=STEMCraftRulesEditor({esc,iconSvg:icon=>'<svg data-icon="'+icon+'"></svg>' ,updateMessage:()=>{},nextId:()=>++sequence});
      const catalogue=[
        {id:'armour-worn',label:'wears this armour',category:'event',contexts:['ATTACHED_ROOT'],children:'WORN',
          'event-values':{player:'player'},'event-heading':['While','{player}','wears this armour'],fields:[]},
        {id:'set-variable',label:'set variable',category:'variable',contexts:['WORN'],children:'',
          fields:[{id:'variable-name',kind:'variable-name'},{id:'variable-value',kind:'variable-value'}]},
        {id:'if-expression',label:'if',category:'control',contexts:['WORN'],children:'WORN',
          fields:[{id:'test',kind:'expression'}]},
        {id:'say',label:'say',category:'action',contexts:['WORN'],children:'',fields:[{id:'message',kind:'say-value'}]}
      ];
      const program=[{type:'attached-events',children:[{type:'armour-worn',children:[
        {type:'set-variable','variable-name':'cloud_spot','variable-value':{kind:'position',value:{kind:'coordinates',x:0,y:63,z:0}}},
        {type:'if-expression',test:{op:'number-compare',relation:'eq',left:4,right:4},children:[{type:'say',message:'hello'}]}
      ]}]}];
      window.openVariableFixture = (value,draft=null) => {
        document.querySelector('main').innerHTML=editor.render({attributes:{
        '$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(catalogue)
        }}, value,' name="rule"','');
        editor.bind(document.querySelector('[data-rule-list]'),draft);
      };
      window.openVariableFixture(program);
      const w=Blockly.getMainWorkspace(), input=document.querySelector('[name=rule]');
      if (!w) throw new Error(document.querySelector('[data-rule-list]').innerText);
      const hat=w.getTopBlocks(false)[0], setter=hat.getInputTargetBlock('DO'), condition=setter.getNextBlock();
      const setSocket=setter.getInput('VARIABLE_VALUE').connection;
      const logicSocket=condition.getInput('TEST').connection;
      const constants=w.getRenderer().getConstants();
      const comparison=condition.getInputTargetBlock('TEST');
      const prefix=comparison.type.replace(/compare_eq$/,'');
      const make=(id,field,value)=>{
        const block=w.newBlock(prefix+id);
        block.initSvg();
        block.setFieldValue(value,field);
        block.render();
        return block;
      };
      const numberOp=JSON.parse(input.value)[0].children[0].children[1].test;
      const readRule=()=>JSON.parse(input.value)[0].children[0].children;
      const left=comparison.getInput('LEFT').connection, right=comparison.getInput('RIGHT').connection;
      left.setShadowState(null);right.setShadowState(null);
      const leftText=make('text','TEXT','minecraft:air'), rightText=make('text','TEXT','minecraft:air');
      left.connect(leftText.outputConnection);right.connect(rightText.outputConnection);
      const textError=input.ruleSync(), textOp=readRule()[1].test;
      right.disconnect();
      right.connect(make('number','NUMBER',4).outputConnection);
      const mismatch=input.ruleSync();
      return {
        variableRound: constants.shapeFor(setSocket)===constants.ROUNDED,
        conditionDiamond: constants.shapeFor(logicSocket)===constants.HEXAGONAL,
        locationConnection: setSocket.targetBlock().type.endsWith('_coordinates'),
        variableValue: readRule()[0]['variable-value'],
        unified: comparison.type.endsWith('_compare_eq') && !comparison.type.endsWith('number_compare_eq'),
        numberOp,textError,textOp,mismatch
      };
    });
    assert.equal(result.variableRound,true);
    assert.equal(result.conditionDiamond,true);
    assert.equal(result.locationConnection,true);
    assert.deepEqual(result.variableValue,{kind:'position',value:{kind:'coordinates',x:0,y:63,z:0}});
    assert.equal(result.unified,true);
    assert.deepEqual(result.numberOp,{op:'number-compare',relation:'eq',left:4,right:4});
    assert.equal(result.textError,'');
    assert.deepEqual(result.textOp,{op:'text-equals',relation:'eq',left:'minecraft:air',right:'minecraft:air'});
    assert.match(result.mismatch,/Compare two numbers/);
    const showVariables=()=>page.evaluate(()=>{
      const toolbox=Blockly.getMainWorkspace().getToolbox();
      toolbox.setSelectedItem(toolbox.getToolboxItems().find(category=>category.getName()==='Variables'));
    });
    const namesInDrawer=()=>page.evaluate(()=>Blockly.getMainWorkspace().getToolbox().getFlyout()
      .getWorkspace().getAllBlocks(false).map(block=>block.getFieldValue('VARIABLE')).filter(Boolean));
    const reopen=async useBrowserDraft=>{
      await page.evaluate(useBrowserDraft=>{
        const input=document.querySelector('[name=rule]');
        const program=JSON.parse(input.value), draft=input.ruleDraftSnapshot();
        // For browser draft recovery, the new variable was not saved on the server.
        if (useBrowserDraft) delete program[0]['editor-layout'].variables;
        Blockly.getMainWorkspace().dispose();
        window.openVariableFixture(program,useBrowserDraft ? draft : null);
      },useBrowserDraft);
      await showVariables();
    };
    await reopen(false); // Clear the intentionally mismatched comparison.
    const makeVariable=page.locator('.blocklyFlyoutButton').filter({hasText:'Make a variable'});
    await makeVariable.click();
    const dialog=page.getByRole('dialog',{name:'Make a variable'});
    await dialog.getByRole('textbox',{name:'Variable name'}).fill('next-cloud');
    await dialog.getByRole('button',{name:'Create variable'}).click();
    await dialog.waitFor({state:'hidden'});
    assert.ok((await namesInDrawer()).includes('next-cloud'));
    await reopen(true);
    assert.ok((await namesInDrawer()).includes('next-cloud'),'Browser draft names must populate the drawer');
    await makeVariable.click();
    await dialog.getByRole('textbox',{name:'Variable name'}).fill('next-cloud');
    await dialog.getByRole('button',{name:'Create variable'}).click();
    await dialog.getByRole('alert').filter({hasText:'already exists'}).waitFor();
    await dialog.getByRole('button',{name:'Cancel'}).click();
    await reopen(false);
    assert.ok((await namesInDrawer()).includes('next-cloud'),'Saved unused variable must repopulate the drawer');
    const toolboxSearch=page.locator('[data-rule-search] input');
    await toolboxSearch.fill('next-cloud');
    assert.deepEqual([...new Set(await namesInDrawer())],['next-cloud']);
    for (const label of ['Undo','Add note','Fullscreen']) {
      const button=page.getByRole('button',{name:label,exact:true});
      assert.equal(await button.locator('svg').count(),1);
      assert.equal(await button.textContent(),'');
      assert.equal(await button.getAttribute('title'),label);
    }
    await page.getByRole('button',{name:'Fullscreen',exact:true}).click();
    const exit=page.getByRole('button',{name:'Exit fullscreen'});
    assert.equal(await exit.locator('svg').getAttribute('data-icon'),'shrink-corners');
    assert.equal(await exit.getAttribute('aria-pressed'),'true');
    await exit.click();
    assert.equal(await page.getByRole('button',{name:'Fullscreen',exact:true}).getAttribute('aria-pressed'),'false');
    console.log('Variable Location socket is round; one equality block saves number or text comparisons.');
  } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
