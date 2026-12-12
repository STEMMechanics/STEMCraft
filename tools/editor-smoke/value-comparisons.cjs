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
        {id:'place-workshop-block',label:'set block',category:'blocks',contexts:['WORN'],children:'',
          fields:[{id:'material',kind:'action-message',label:'',initial:'white_wool'},{id:'position',kind:'position',label:'at'}]},
        {id:'unset-variable',label:'unset',category:'variable',contexts:['WORN'],children:'',
          fields:[{id:'variable-name',kind:'variable-name'}]},
        {id:'give-effect',label:'give effect',category:'target',contexts:['WORN'],children:'',fields:[
          {id:'effect',kind:'action-message',label:'',initial:'speed'},
          {id:'level',kind:'number',label:'level',min:1,max:3,initial:1},
          {id:'duration',kind:'number',label:'for',min:1,max:30,initial:10,suffix:'sec'}]},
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
        '$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(catalogue),
        '$effect-choices':JSON.stringify(['speed','wither','nausea','poison','minecraft_test:extra_effect']),
        '$reporters':JSON.stringify([{id:'entry-material',label:'material of',kind:'text',category:'items'}])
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
      const droppedProgram=JSON.parse(input.value)[0];
      const paused=hat.stemDraftWarning;
      const draftHasHat=droppedProgram['editor-layout']?.drafts?.some(row=>row.block.type==='armour-worn');
      // Keep the earlier snapshot for the assertions below. Fix the slot before proceeding with other editor tests.
      right.disconnect();
      right.connect(make('text','TEXT','minecraft:air').outputConnection);
      input.ruleSync();
      return {
        variableRound: constants.shapeFor(setSocket)===constants.ROUNDED,
        conditionDiamond: constants.shapeFor(logicSocket)===constants.HEXAGONAL,
        locationConnection: setSocket.targetBlock().type.endsWith('_coordinates'),
        variableValue: readRule()[0]['variable-value'],
        unified: comparison.type.endsWith('_compare_eq') && !comparison.type.endsWith('number_compare_eq'),
        numberOp,textError,textOp,mismatch,paused,draftHasHat,compiledCount:droppedProgram.children.length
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
    assert.equal(result.mismatch,'');
    assert.match(result.paused,/Compare two numbers/);
    assert.equal(result.draftHasHat,true);
    assert.equal(result.compiledCount,0);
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
    const newBlockRoundTrip = await page.evaluate(() => {
      const input=document.querySelector('[name=rule]');
      const program=JSON.parse(input.value);
      const location={kind:'coordinates',x:12,y:64,z:-8};
      const script=program[0].children[0];
      program[0]['editor-layout'].variables=['cloud_spot','next-cloud'];
      script.children=[
        {type:'unset-variable','variable-name':'next-cloud'},
        {type:'if-expression',test:{op:'variable-is-unset',name:'next-cloud'},children:[
          {type:'say',message:{kind:'text',value:{property:'material-of',kind:'block-at',position:location,'direct-location':true}}}
        ]},
        {type:'if-expression',test:{op:'location-is-solid',position:location},children:[
          {type:'place-workshop-block',position:location,material:'white_wool'},
          {type:'say',message:{kind:'text',value:{property:'player-name',kind:'owner'}}},
          {type:'give-effect',effect:'wither',duration:{reporter:'arithmetic',operator:'add',left:2,right:3},level:2},
          {type:'if-expression',test:{op:'has-effect',player:'owner',effect:'wither'},children:[
            {type:'give-effect',effect:{'text-op':'random-text-from-list',list:{kind:'split-text',text:'weakness|slowness',separator:'|'}},
              duration:2,level:1}
          ]},
          {type:'if-expression',test:{op:'text-in-list',text:'WITHER',list:{kind:'player-effects',player:'owner'}},
            children:[{type:'say',message:{kind:'text',value:'Has Wither'}}]},
          {type:'if-expression',test:{op:'any-list-items-in',left:{kind:'split-text',text:'wither|slowness',separator:'|'},right:{kind:'player-effects',player:'owner'}},
            children:[{type:'say',message:{kind:'text',value:'Any'}}]}
        ]}
      ];
      Blockly.getMainWorkspace().dispose();
      window.openVariableFixture(program);
      const workspace=Blockly.getMainWorkspace();
      const material=workspace.getAllBlocks(false).find(block=>/reporter[-_]entry[-_]material$/.test(block.type));
      if (!material) throw new Error(JSON.stringify({blocks:workspace.getAllBlocks(false).map(x=>x.type), raw:input.value}));
      const raw=JSON.parse(document.querySelector('[name=rule]').value)[0].children[0].children;
      const setBlock=workspace.getAllBlocks(false).find(block=>block.type.endsWith('_place_workshop_block'));
      const effect=workspace.getAllBlocks(false).find(block=>block.type.endsWith('_give_effect'));
      const dropdown=effect.getInputTargetBlock('ACTION_effect');
      if (!(dropdown.getField('EFFECT') instanceof Blockly.FieldDropdown)) throw new Error('Missing effect dropdown');
      if (effect.getInputTargetBlock('EFFECT_level').getFieldValue('NUMBER') !== 2) throw new Error('Missing numeric shadow');
      return {effectLabel:effect.getInput('HEADER').fieldRow.map(field=>field.getText()).join(' '),effectChoices:dropdown.getField('EFFECT').getOptions(false).map(([,value])=>value),setBlockLabel:setBlock.inputList.map(input=>input.fieldRow.map(field=>field.getText()).join(' ')).join(' ').trim(),
        setBlockSockets:setBlock.inputList.map(input=>input.name),
        direct:material.getInputTargetBlock('OBJECT').type.endsWith('_coordinates'),
        hasLocation:material.getInput('OBJECT').connection.getCheck().includes('StemcraftPosition'),
        raw};
    });
    assert.equal(newBlockRoundTrip.direct,true);
    assert.equal(newBlockRoundTrip.hasLocation,true);
    assert.equal(newBlockRoundTrip.raw[0]['variable-name'],'next-cloud');
    assert.equal(newBlockRoundTrip.raw[0].type,'unset-variable');
    assert.deepEqual(newBlockRoundTrip.raw[1].test,{op:'variable-is-unset',name:'next-cloud'});
    assert.equal(newBlockRoundTrip.raw[1].children[0].message.value['direct-location'],true);
    assert.deepEqual(newBlockRoundTrip.raw[2].test,{
      op:'location-is-solid',position:{kind:'coordinates',x:12,y:64,z:-8}
    });
    assert.match(newBlockRoundTrip.setBlockLabel,/set block at to/);
    assert.deepEqual(newBlockRoundTrip.setBlockSockets,['HEADER','POSITION','ACTION_material']);
    assert.equal(newBlockRoundTrip.raw[2].children[0].type,'place-workshop-block');
    assert.equal(newBlockRoundTrip.raw[2].children[0].material,'white_wool');
    assert.deepEqual(newBlockRoundTrip.raw[2].children[1].message.value,{property:'player-name',kind:'owner'});
    assert.equal(newBlockRoundTrip.effectLabel,'give effect');
    for (const effect of ['wither','nausea','poison','minecraft_test:extra_effect'])
      assert.ok(newBlockRoundTrip.effectChoices.includes(effect));
    assert.deepEqual(newBlockRoundTrip.raw[2].children[2].duration,{reporter:'arithmetic',operator:'add',left:2,right:3});
    assert.deepEqual(newBlockRoundTrip.raw[2].children[3].test,{op:'has-effect',player:'owner',effect:'wither'});
    assert.deepEqual(newBlockRoundTrip.raw[2].children[3].children[0].effect,{
      'text-op':'random-text-from-list',list:{kind:'split-text',text:'weakness|slowness',separator:'|'}
    });
    assert.deepEqual(newBlockRoundTrip.raw[2].children[4].test,{op:'text-in-list',text:'WITHER',list:{kind:'player-effects',player:'owner'}});
    assert.deepEqual(newBlockRoundTrip.raw[2].children[5].test,{op:'any-list-items-in',
      left:{kind:'split-text',text:'wither|slowness',separator:'|'},right:{kind:'player-effects',player:'owner'}});
    await showVariables();
    const palette = await page.evaluate(() => {
      const flyout=Blockly.getMainWorkspace().getToolbox().getFlyout();
      return flyout.getContents().map(entry=>entry.getElement()).filter(block=>block.getField?.('VARIABLE')).map(block=>{
        const field=block.getField('VARIABLE');
        return {type:block.type.match(/(get|set|unset|type_of)_variable$|variable_is_unset$/)?.[0],
          name:field.getValue(),text:block.toString(),dropdown:field instanceof Blockly.FieldDropdown,
          choices:field instanceof Blockly.FieldDropdown ? field.getOptions(false).map(([,value])=>value) : []};
      });
    });
    assert.deepEqual(palette.map(block=>block.type),[
      'get_variable','get_variable','set_variable','unset_variable','type_of_variable','variable_is_unset'
    ]);
    assert.deepEqual(palette.slice(0,2).map(({text,dropdown})=>[text,dropdown]),
      [['cloud_spot',false],['next-cloud',false]]);
    assert.ok(palette.slice(2).every(block=>block.dropdown &&
      JSON.stringify(block.choices)===JSON.stringify(['cloud_spot','next-cloud'])));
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
