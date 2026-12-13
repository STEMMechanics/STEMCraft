const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

(async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_EXECUTABLE || undefined,headless:true,args:['--no-sandbox']});
  try {
    const page = await browser.newPage();
    await page.setContent('<main style="width:1000px"></main>');
    for (const file of ['editor.css','site.css','rules-editor.css'])
      await page.addStyleTag({path:path.resolve(__dirname,'../../plugin/src/main/resources/www/assets',file)});
    for (const file of ['vendor/blockly/blockly_compressed.js','vendor/blockly/en.js','rules-editor.js'])
      await page.addScriptTag({path:path.resolve(__dirname,'../../plugin/src/main/resources/www/assets',file)});
    const verified = await page.evaluate(async () => {
      let id = 0;
      const esc = text => String(text).replace(/&/g,'&amp;').replace(/"/g,'&quot;').replace(/</g,'&lt;');
      const editor = STEMCraftRulesEditor({esc,iconSvg:()=>'',updateMessage:'',nextId:()=>++id});
      const spec = [
        {id:'mob-hurt',label:'When this mob takes damage',category:'event',children:'DAMAGE',contexts:['ATTACHED_ROOT'],
          'event-values':{player:'player'},fields:[]},
        {id:'armour-worn',label:'Every second while a player wears this armour',category:'event',
          children:'DAMAGE',contexts:['ATTACHED_ROOT'],'event-values':{player:'player'},
          'event-heading':['Every','[[interval]]','[[unit]]','while','{player}','wears this armour'],
          fields:[{id:'interval',kind:'number',initial:1,min:1,max:1200},
            {id:'unit',kind:'choice',initial:'seconds',choices:['seconds','ticks']}]},
        ...[
          ['mob-tick','interval',1,'seconds','while this mob is loaded'],
          ['while-active','every',1,'seconds','while scripts are active for'],
          ['item-while-held','interval',5,'ticks','while holding'],
          ['item-while-carried','interval',5,'ticks','while carrying']
        ].map(([id,amount,initial,unit,suffix])=>({
          id,label:'Every',category:'event',children:'DAMAGE',contexts:['ATTACHED_ROOT'],
          'event-heading':['Every','[['+amount+']]','[[unit]]',suffix,'{player}'],
          'event-values':{player:'player'},
          fields:[{id:amount,kind:'number',initial,min:1,max:1200},
            {id:'unit',kind:'choice',choices:[unit,unit==='ticks'?'seconds':'ticks']}]
        })),
        ...[['spawn-mob','mob','chicken'],['spawn-custom-mob','custom-id','lab/friendly-zombie']].map(([id,key,initial])=>
          ({id,label:id==='spawn-mob'?'spawn':'spawn custom mob',category:'mobs',contexts:['DAMAGE'],children:'',fields:[
            {id:key,kind:'action-message',initial},{id:'position',kind:'position'}]})),
        {id:'wait',label:'wait',category:'control',contexts:['DAMAGE'],children:'',fields:[
          {id:'amount',kind:'number-value',initial:1},{id:'unit',kind:'choice',initial:'seconds',choices:['seconds','ticks']}]},
        {id:'scale-mob',label:'set size of',category:'mobs',contexts:['DAMAGE'],children:'',fields:[
          {id:'subject',kind:'mob-reference'},{id:'scale',kind:'number-value',initial:2}]},
        {id:'tag-mob',label:'tag',category:'mobs',contexts:['DAMAGE'],children:'',fields:[
          {id:'subject',kind:'mob-reference'},{id:'tag',label:'as',kind:'text',initial:'wave-one'}]},
        {id:'tell',label:'tell',category:'target',contexts:['DAMAGE'],children:'',fields:[
          {id:'recipients',kind:'recipients'},{id:'message',kind:'say-value'},{id:'message-type',kind:'text',initial:'info'}]},
        {id:'say',label:'say',category:'target',contexts:['DAMAGE'],children:'',fields:[{id:'message',kind:'say-value'}]}
      ];
      const pos = {kind:'in-front',steps:3,player:'owner'};
      const program = [{type:'attached-events',children:[{type:'mob-hurt',children:[
        {type:'spawn-mob',mob:'axolotl',position:pos,result:'spawn-a'},
        {type:'spawn-custom-mob','custom-id':'lab/friendly-zombie',position:{kind:'coordinates',x:0,y:64,z:0},result:'spawn-b'},
        {type:'tell',recipients:{kind:'online-players'},message:{kind:'list-value',value:{kind:'mobs-in-range',radius:6,position:pos}}},
        {type:'tell',recipients:{kind:'players-in-world',world:'creative'},'message-type':'warning',message:'Hello'},
        {type:'tell',recipients:{kind:'players-in-range',radius:5,'exclude-owner':false,position:pos},message:'Hello'},
        {type:'tell',recipients:{kind:'players-in-range',radius:4,'exclude-owner':true,position:pos},message:'Hello'},
        {type:'say',message:'Legacy private message'},
        {type:'scale-mob',subject:'spawn:spawn-a',scale:2}
      ]}]}];
      const attributes = {'$root-type':'attached-events','$root-context':'ATTACHED_ROOT','$catalogue':JSON.stringify(spec),
        '$vanilla-mob-choices':'["chicken","axolotl"]','$custom-mob-choices':'["lab/friendly-zombie","events/snowman"]'};
      function open(data,draft = null) {
        document.querySelector('main').innerHTML=editor.render({attributes},data,' name="rules"','');
        const root=document.querySelector('[data-rule-list]');
        editor.bind(root,draft);
        return [Blockly.getMainWorkspace(),root.querySelector('[name=rules]')];
      }
      const [ws,input] = open(program);
      if (!ws) throw Error(document.querySelector("main").innerText);
      const one = ws.getTopBlocks(false)[0].getInputTargetBlock('DO'), two = one.getNextBlock();
      const tail = b => b.inputList.map(i=>i.name).indexOf('SPAWN_RESULT') > b.inputList.map(i=>i.name).indexOf('POSITION');
      if (![one,two].every(b=>tail(b)&&b.getInput('SPAWN_RESULT').fieldRow.length===1)) throw Error('Chip is not after the location');
      const vanilla = one.getInputTargetBlock('ACTION_mob');
      const custom = two.getInputTargetBlock('ACTION_custom-id');
      if (vanilla.getField('MOB').getOptions().length!==2 || custom.getField('MOB').getOptions().length!==2)
        throw Error('Dropdowns did not load');
      if (!one.getInputTargetBlock('POSITION').getInputTargetBlock('STEPS').isShadow())
        throw Error('Typed default step missing');
      const replacement = (block,socket,label,field,value) => {
        const prefix=block.type.match(/^sc_rule_\d+_/)[0];
        const chip=block.workspace.newBlock(prefix+label.replaceAll('-','_'));
        chip.initSvg();
        chip.setFieldValue(value,field);
        const connection=block.getInput(socket).connection;
        connection.connect(chip.outputConnection);
        if (connection.targetBlock()!==chip) throw Error(socket+' did not accept '+label);
      };
      replacement(one,'ACTION_mob','text','TEXT','chicken');
      replacement(two,'ACTION_custom-id','text','TEXT','events/snowman');
      replacement(one.getInputTargetBlock('POSITION'),'STEPS','number','NUMBER','-2');
      const coordinates=two.getInputTargetBlock('POSITION');
      if (!['X','Y','Z'].every(axis=>coordinates.getInputTargetBlock(axis)?.isShadow())) throw Error('Coordinate defaults are not editable shadows');
      replacement(coordinates,'X','number','NUMBER','12');
      const hatBlock=one.getSurroundParent();
      const precondition=(id,block)=>Blockly.ContextMenuRegistry.registry.getItem(id).preconditionFn({block});
      if (precondition('blockInline',coordinates)!=='hidden' ||
          precondition('blockCollapseExpand',one)!=='hidden' ||
          precondition('blockCollapseExpand',hatBlock)==='hidden')
        throw Error('Unexpected layout options in the block menu');
      const spawnChip=one.getInput('SPAWN_RESULT').fieldRow[0];
      const playerChip=hatBlock.getInput('HEADER').fieldRow.find(field=>field.key==='player');
      input.ruleSync();
      if (!spawnChip.getText().includes('chicken') || !two.getInput('SPAWN_RESULT').fieldRow[0].getText().includes('snowman'))
        throw Error('Spawn results did not take their names from the mob');
      const rename = async (chip,label) => {
        chip.getSvgRoot().dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,clientX:140,clientY:140}));
        const action=[...document.querySelectorAll('[role=menuitem]')].find(item=>item.textContent.includes('Rename result'));
        if (!action) throw Error('The chip did not open its rename menu');
        const menu=action.closest('.blocklyContextMenu');
        if (!menu || menu.scrollHeight > menu.clientHeight)
          throw Error('The result menu scrolls even though there is room: '+menu?.scrollHeight+'/'+menu?.clientHeight);
        for (const type of ['pointerdown','mousedown','pointerup','mouseup','click'])
          action.dispatchEvent(new MouseEvent(type,{bubbles:true,button:0,clientX:145,clientY:145}));
        if (!document.querySelector('dialog[open]')) action.click();
        await new Promise(resolve=>setTimeout(resolve,65));
        const dialog = document.querySelector('dialog[open]');
        if (!dialog) throw Error('The rename dialog did not open');
        dialog.querySelector('input').value=label;
        dialog.querySelector('button[value=rename]').click();
        await new Promise(resolve=>setTimeout(resolve,50));
      };
      await rename(spawnChip,'village guard');
      await rename(playerChip,'visitor');
      const firstSay = two.getNextBlock(), worldSay = firstSay.getNextBlock(), rangeSay = worldSay.getNextBlock();
      if (firstSay.getInputTargetBlock('RECIPIENTS').getInput('')?.fieldRow?.[0]?.getText() !== 'all players'
        && !firstSay.getInputTargetBlock('RECIPIENTS').type.endsWith('_say_all')) throw Error('Default broadcast chip missing');
      replacement(firstSay.getInputTargetBlock('MESSAGE'),'RADIUS','text','TEXT','12');
      replacement(firstSay,'RECIPIENTS','text','TEXT','James');
      const world=worldSay.getInputTargetBlock('RECIPIENTS').getInputTargetBlock('WORLD');
      const join=ws.newBlock(world.type.match(/^sc_rule_\d+_/)[0]+'string_join');
      join.initSvg();
      world.getInput('NAME').connection.connect(join.outputConnection);
      replacement(join,'text','text','TEXT','crea');
      replacement(join,'other','text','TEXT','tive');
      replacement(rangeSay.getInputTargetBlock('RECIPIENTS'),'RADIUS','number','NUMBER','9');
      replacement(rangeSay.getNextBlock().getInputTargetBlock('RECIPIENTS'),'RADIUS','number','NUMBER','10');
      const size=rangeSay.getNextBlock().getNextBlock().getNextBlock();
      if (size.getInputTargetBlock('NUMBER')?.getFieldValue('NUMBER')!==2) throw Error('The typed size did not reopen');
      const resultReporter=size.getInputTargetBlock('MOB_subject');
      if (resultReporter?.stemResultReporter.field.getValue() !== 'village guard')
        throw Error('The connected chip did not update');
      const divide=ws.newBlock(size.type.match(/^sc_rule_\d+_/)[0]+'arithmetic_divide');
      divide.initSvg();
      size.getInput('NUMBER').connection.connect(divide.outputConnection);
      replacement(divide,'LEFT','number','NUMBER','3');
      replacement(divide,'RIGHT','number','NUMBER','2');
      const err=input.ruleSync();
      if (err) throw Error(err);
      const saved=JSON.parse(input.value);
      ws.dispose();
      const [reopened,input2]=open(saved);
      const reopenedHat=reopened.getTopBlocks(false)[0];
      const reopenedSpawn=reopenedHat.getInputTargetBlock('DO');
      if (!reopenedSpawn.getInput('SPAWN_RESULT').fieldRow[0].getText().includes('village guard') ||
          !reopenedHat.getInput('HEADER').fieldRow.find(field=>field.key==='player').getText().includes('visitor'))
        throw Error('Result names did not survive save and reopen');
      const toolbox=reopened.getToolbox();
      toolbox.showCategories();
      const blocks=toolbox.getFlyout().getWorkspace().getAllBlocks(false);
      if (blocks.length < 10 || blocks.some(block=>!block.getTooltip()?.trim()))
        throw Error('A block in the drawer is missing hover help');
      const tag=blocks.find(block=>block.type.endsWith('_tag_mob'));
      if (!tag?.getTooltip().includes('hidden tag')) throw Error('Tag as does not explain what it changes');
      const path=tag.getSvgRoot().querySelector('.blocklyPath');
      for(const type of ['pointerover','pointermove'])
        path.dispatchEvent(new PointerEvent(type,{bubbles:true,clientX:120,clientY:120}));
      await new Promise(resolve=>setTimeout(resolve,1000));
      const tooltip=document.querySelector('.blocklyTooltipDiv');
      if (getComputedStyle(tooltip).display==='none' || !tooltip.textContent.includes('hidden tag'))
        throw Error('Tag as did not show its help on hover in the drawer');
      path.dispatchEvent(new PointerEvent('pointerout',{bubbles:true}));
      const error=input2.ruleSync();
      const [roundTrip]=JSON.parse(input2.value)[0].children;
      reopened.dispose();

      // Older local drafts used a dropdown for vanilla or a plain field for custom mobs.
      const legacyDraft={blocks:[
        {x:24,y:32,block:{type:'spawn-mob',fields:{mob:'Minecraft:Axolotl'}}},
        {x:24,y:88,block:{type:'spawn-custom-mob',inputs:{'ACTION_custom-id':{
          shadow:{type:'text',fields:{TEXT:'events/snowman'}}
        }}}}
      ]};
      const [recovered] = open(program,legacyDraft);
      const [legacyVanilla,legacyCustom]=recovered.getTopBlocks(true);
      for (const [block,socket,expected] of [
        [legacyVanilla,'ACTION_mob','axolotl'],[legacyCustom,'ACTION_custom-id','events/snowman']
      ]) {
        const picker = block.getInputTargetBlock(socket);
        const field = picker.getField('MOB');
        if (!field || field.getValue()!==expected) throw Error('Draft lost its mob dropdown: '+socket);
        field.showEditor_();
        const selected = [...document.querySelectorAll('.blocklyMenuItem')].some(item=>item.textContent.includes(expected));
        if (!selected) throw Error('The mob menu did not open: '+socket);
        Blockly.DropDownDiv.hideWithoutAnimation();
      }
      recovered.dispose();

      attributes['$custom-mob-choices']='[]';
      const [empty] = open(program,{blocks:[{x:24,y:32,block:{type:'spawn-custom-mob'}}]});
      const unset = empty.getTopBlocks(true)[0];
      const status=document.querySelector('[data-rule-status]');
      if (!status.hidden || status.textContent) throw Error('Loose blocks displayed a status message');
      const savedDrafts=JSON.parse(document.querySelector('[name=rules]').value)[0]['editor-layout'].drafts;
      if (savedDrafts.length !== 1 || savedDrafts[0].block.type !== 'spawn-custom-mob')
        throw Error('A loose block was not kept in the saved draft');
      const picker = unset.getInputTargetBlock('ACTION_custom-id');
      if (picker.getField('MOB')?.getOptions()[0]?.[0] !== 'No custom mobs loaded')
        throw Error('An empty custom mob catalogue hid the dropdown');
      replacement(unset,'ACTION_custom-id','text','TEXT','events/snowman');
      if (!unset.getInput('ACTION_custom-id').connection.getShadowState())
        throw Error('Replacing the picker removed its fallback dropdown');
      empty.dispose();

      const [armour,armourInput]=open([{type:'attached-events',children:[
        {type:'armour-worn',children:[{type:'say',message:'Timer'}]}
      ]}]);
      const timer=armour.getTopBlocks(false)[0];
      const heading=timer.getInput('HEADER').fieldRow.map(field=>field.getText()).join(' ');
      if (!heading.startsWith('Every 1 seconds while') || !heading.endsWith('wears this armour'))
        throw Error('The legacy timer did not get the editable one-second default: '+heading);
      timer.setFieldValue('ticks','unit');
      timer.setFieldValue(7,'interval');
      if (armourInput.ruleSync()) throw Error('The tick timer could not be saved');
      const timed=JSON.parse(armourInput.value)[0].children[0];
      if (timed.unit!=='ticks' || timed.interval!==7) throw Error('The edited interval did not persist');
      armour.dispose();
      const [timerReopened]=open([{type:'attached-events',children:[timed]}]);
      const reopenedTimer=timerReopened.getTopBlocks(false)[0];
      if (reopenedTimer.getFieldValue('interval')!==7 || reopenedTimer.getFieldValue('unit')!=='ticks')
        throw Error('The edited interval did not reopen');
      timerReopened.dispose();
      for (const type of ['mob-tick','while-active','item-while-held','item-while-carried']) {
        const [ctx,field]=open([{type:'attached-events',children:[{type,children:[{type:'say',message:'Timer'}]}]}]);
        const event=ctx.getTopBlocks(false)[0], amount=type==='while-active'?'every':'interval';
        event.setFieldValue('ticks','unit');
        event.setFieldValue(9,amount);
        if (field.ruleSync()) throw Error('This timer could not be saved: '+type);
        const saved=JSON.parse(field.value)[0].children[0];
        if (saved.unit!=='ticks' || saved[amount]!==9) throw Error('Timer lost the chosen interval: '+type);
        ctx.dispose();
      }
      const [waitWorkspace,waitInput]=open([{type:'attached-events',children:[
        {type:'mob-hurt',children:[{type:'wait',amount:1,unit:'seconds'}]}
      ]}]);
      const waitBlock=waitWorkspace.getTopBlocks(false)[0].getInputTargetBlock('DO');
      const duration=waitBlock.getInputTargetBlock('NUMBER');
      if (!duration.isShadow() || duration.getFieldValue('NUMBER')!==1) throw Error('Wait needs a typed default of 1');
      const unit=waitBlock.getField('unit');
      if (!unit || unit.getValue()!=='seconds' || waitBlock.inputList.indexOf(waitBlock.inputList.find(input=>input.fieldRow.includes(unit)))<=
          waitBlock.inputList.indexOf(waitBlock.getInput('NUMBER'))) throw Error('Wait should show its unit after the number');
      waitBlock.setFieldValue('ticks','unit');
      replacement(waitBlock,'NUMBER','number','NUMBER','7');
      if (waitInput.ruleSync()) throw Error('Wait failed to save');
      const waitSaved=JSON.parse(waitInput.value)[0].children[0].children[0];
      if (waitSaved.amount!==7 || waitSaved.unit!=='ticks') throw Error('Wait lost its duration or unit');
      waitWorkspace.dispose();
      return {error,children:roundTrip.children};
    });
    assert.equal(verified.error,'');
    assert.equal(verified.children[0].result,'spawn-a');
    assert.equal(verified.children[0].mob,'chicken');
    assert.equal(verified.children[0].position.steps,-2);
    assert.equal(verified.children[1].result,'spawn-b');
    assert.equal(verified.children[1]['custom-id'],'events/snowman');
    assert.deepEqual(verified.children[1].position,{kind:'coordinates',x:12,y:64,z:0});
    assert.deepEqual(verified.children[2].message.value.radius,{text:'12'});
    assert.deepEqual(verified.children[2].recipients,{kind:'named-player',name:'James'});
    assert.deepEqual(verified.children[3].recipients,{kind:'players-in-world',world:{text:{'text-op':'join',text:'crea',other:'tive'}}});
    assert.equal(verified.children[3]['message-type'],'warning');
    assert.equal(verified.children[4].recipients.radius,9);
    assert.equal(verified.children[4].recipients['exclude-owner'],false);
    assert.equal(verified.children[5].recipients.radius,10);
    assert.equal(verified.children[5].recipients['exclude-owner'],true);
    assert.deepEqual(verified.children[6].recipients,{kind:'player'});
    assert.deepEqual(verified.children[7].scale,{reporter:'arithmetic',operator:'divide',left:3,right:2});
    console.log('Both spawn dropdowns accept Text and keep their chips at the end; distance and range sockets round-trip.');
  } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1;});
