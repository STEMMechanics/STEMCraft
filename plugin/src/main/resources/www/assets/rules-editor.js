// Blockly owns interaction and rendering. Only validated STEMCraft rule data is saved or run.
window.STEMCraftRulesEditor = ({esc, iconSvg, updateMessage, nextId}) => {
    const mounts = new Map();
    let observer, scratchTheme;
    const palette = {
        event:['#ffbf00','#e6ac00','#cc9900'], control:['#ffab19','#ec9c12','#cf8b17'], list:['#d55489','#b84977','#9b365e'],
        target:['#5cb1d6','#47a3ca','#2e8eb8'], condition:['#59c059','#46b946','#389438'],
        action:['#4c97ff','#4280d7','#3373cc'], reporter:['#5cb1d6','#47a3ca','#2e8eb8'],
        math:['#439b35','#37872c','#286a20'], inventory:['#d87924','#bf661c','#9e5014'],
        world:['#149876','#0d8063','#09634e'], positions:['#3d73dd','#3264c7','#254ea3'],
        chip:['#127d79','#106c68','#09514f'], literal:['#9966ff','#855cd6','#774dcb'], values:['#9966ff','#855cd6','#774dcb']
    };
    const styleName = category => 'scratch_' + (palette[category] ? category : 'action');
    const categoryColour = name => palette[name]?.[0] || palette.action[0];
    const getTheme = B => scratchTheme ||= B.Theme.defineTheme('stemcraft_scratch', {
        base:B.Themes.Classic, name:'stemcraft_scratch',
        blockStyles:Object.fromEntries(Object.entries(palette).map(([kind,[colourPrimary,colourSecondary,colourTertiary]]) =>
            [styleName(kind),{colourPrimary,colourSecondary,colourTertiary,hat:kind === 'event' ? 'cap' : undefined}])),
        componentStyles:{
            workspaceBackgroundColour:'#f8f8f8', toolboxBackgroundColour:'#ffffff',
            toolboxForegroundColour:'#575e75', flyoutBackgroundColour:'#f5f5f5',
            flyoutForegroundColour:'#575e75', flyoutOpacity:1, scrollbarColour:'#b6bbc7',
            scrollbarOpacity:0.8, insertionMarkerColour:'#4d97ff', insertionMarkerOpacity:0.3,
            cursorColour:'#855cd6', selectedGlowColour:'#4d97ff', selectedGlowOpacity:0.22
        },
        fontStyle:{family:'Helvetica Neue, Arial, sans-serif',weight:'600',size:12}
    });

    function render(field, value, common, disabled) {
        const options = Object.fromEntries(['catalogue','tool-choices','block-choices','max-blocks','max-depth','root-type','root-context','root-default','reporters','instructions']
            .map(key => [key,field.attributes?.['$'+key] || '']));
        return '<div class="webview-field wide stemcraft-rules" data-rule-list data-rule-options="' +
            esc(JSON.stringify(options)) + '"' + (disabled ? ' data-read-only' : '') + '>' +
            '<input type="hidden"' + common + ' value="' + esc(value || '[]') + '"' + disabled + '>' +
            '<section class="blockly-studio"><div class="blockly-stem-toolbar"><span class="blockly-stem-controls">' +
            (disabled ? '' : '<button type="button" class="button small" data-rule-undo disabled>Undo</button>') +
            '<button type="button" class="button small" data-rule-expand aria-pressed="false">Fullscreen</button></span></div>' +
            '<div class="blockly-stem-canvas"><div class="blockly-stem-mount" aria-label="Rules workspace"></div>' +
            (disabled ? '' : '<button type="button" class="button primary" data-rule-choose-event hidden>Choose an event</button>') +
            '</div><p class="blockly-stem-status" data-rule-status role="status" aria-live="polite" hidden></p></section></div>';
    }

    function bind(root) {
        const B = window.Blockly;
        const input = root.querySelector('input[type=hidden]');
        const studio = root.querySelector('.blockly-studio');
        const host = root.querySelector('.blockly-stem-mount');
        const status = root.querySelector('[data-rule-status]');
        const expand = root.querySelector('[data-rule-expand]');
        const undo = root.querySelector('[data-rule-undo]');
        const chooseEvent = root.querySelector('[data-rule-choose-event]');
        const readOnly = root.hasAttribute('data-read-only');
        let workspace, resize;
        const blockNames = [];
        const showError = message => {
            input.dataset.rulesError = message;
            status.textContent = message;
            status.hidden = false;
            status.classList.add('is-error');
            return message;
        };
        const closeFull = () => {
            studio.classList.remove('blockly-stem-expanded');
            document.body.classList.remove('blockly-stem-full-page');
            expand.setAttribute('aria-pressed','false');
            expand.textContent = 'Fullscreen';
            if (workspace) B.svgResize(workspace);
        };
        if (!B?.inject) {
            showError(updateMessage);
            return;
        }

        if (!observer) {
            observer = new MutationObserver(() => {
                for (const [node,dispose] of mounts) if (!node.isConnected) {
                    mounts.delete(node);
                    dispose();
                }
            });
            // Navigation replaces the workspace. Dispose its Blockly instance without
            // observing Blockly's own (frequent) SVG mutations.
            const area = document.querySelector('#workspace');
            if (area) observer.observe(area,{childList:true});
        }
        const dispose = () => {
            closeFull();
            resize?.disconnect();
            workspace?.dispose();
            blockNames.forEach(name => { delete B.Blocks[name]; });
        };
        mounts.set(root,dispose);

        try {
            const opts = JSON.parse(root.dataset.ruleOptions);
            const specs = JSON.parse(opts.catalogue || '[]');
            const blockChoices = JSON.parse(opts['block-choices'] || '{}');
            const rootType = opts['root-type'];
            const rootContext = opts['root-context'];
            const rootDefault = JSON.parse(opts['root-default'] || '{}');
            const reporters = new Map(JSON.parse(opts.reporters || '[]').map(x => [x.id,x]));
            if (!rootType || !rootContext) throw new Error('The Rules profile did not supply a workspace root.');
            const byId = new Map(specs.map(spec => [spec.id,spec]));
            const saved = JSON.parse(input.value || '[]');
            const lifetime = (saved.length === 1 && saved[0].type === rootType) ?
                saved[0] : {...rootDefault,type:rootType,children:[]};
            if (saved.length && lifetime !== saved[0]) throw new Error('This script format cannot open in the block workspace.');
            const prefix = 'sc_rule_' + nextId() + '_';
            const name = id => prefix + id.replace(/-/g,'_');
            // The toolbox owns the category assignment. Apply that same style to every
            // instance (including shadows), not a separately chosen colour per block.
            const categoryByType = new Map();
            const make = (id, init) => {
                const type = name(id);
                blockNames.push(type);
                B.Blocks[type] = {init() {
                    init.call(this);
                    const category = categoryByType.get(type);
                    if (category) this.setStyle(styleName(category));
                }};
                return type;
            };
            const labels = { '#any':'Any', '#hand':'Empty hand' };
            const display = value => labels[value] || (value?.startsWith('#') ? value.slice(1) + ' (category)' : String(value ?? '').replace(/_/g,' '));
            // Text fields accept every valid Minecraft ID; provide examples without
            // limiting the choices to a short hard-coded material dropdown.
            const textField = (initial,hint) => {
                const field = new B.FieldTextInput(String(initial ?? ''));
                if (hint) field.setTooltip?.(hint);
                return field;
            };
            const examples = source => source === 'tool'
                ? 'Examples: #any, #hand, #pickaxe, iron_shovel. Categories start with #.'
                : 'Examples: ' + [...(blockChoices.examples || []).slice(0,4),...(blockChoices.categories || []).slice(0,2)].join(', ') + '. Categories start with #.';
            const field = option => option.kind === 'number'
                ? new B.FieldNumber(option.initial,option.min,option.max,1)
                : textField(option.initial,option.kind === 'block' || option.kind === 'tool' ? examples(option.kind) : null);
            const hat = spec => spec.contexts.includes(rootContext);
            const registered = specs.filter(spec => spec.id !== rootType);

            const chipOrder = ['block','tool','items','blocks','from','to','cause','damage','applied-damage','damager'];
            const getEventLists = spec => Object.entries(spec?.['event-values'] || {})
                .sort(([a],[b]) => chipOrder.indexOf(a)-chipOrder.indexOf(b) || a.localeCompare(b));
            const workspacePoint = (block, connection) => {
                const position = block.getRelativeToSurfaceXY();
                const offset = connection.getOffsetInBlock();
                return new DOMPoint(position.x + offset.x, position.y + offset.y)
                    .matrixTransform(workspace.getCanvas().getScreenCTM());
            };
            const eventType = key => ({
                block:'StemcraftReporter', tool:'StemcraftReporter', blocks:'StemcraftList', items:'StemcraftList', from:'StemcraftPosition', to:'StemcraftPosition',
                damage:'StemcraftNumber', 'applied-damage':'StemcraftNumber', cause:'StemcraftText', damager:'StemcraftEntity'
            })[key];
            const eventOutputs = key => [eventType(key),...({block:['StemcraftBlock'],tool:['StemcraftItem']}[key] || [])];
            const eventBlockId = key => (eventType(key)==='StemcraftList' ? 'event-list-' : 'event-value-') + key;
            const eventSocket = (key,x,y) => workspace.getAllBlocks(false).reduce((best,block) => {
                if (!block.getSvgRoot()) return best;
                for (const input of block.inputList) {
                    const connection=input.connection;
                    if (!connection?.getCheck()?.some(type => eventOutputs(key).includes(type)) ||
                        (connection.isConnected() && !connection.targetBlock()?.isShadow())) continue;
                    const point=workspacePoint(block,connection);
                    const distance=Math.hypot(x-point.x,y-point.y);
                    if (distance < (best?.distance ?? 62)) best={block,connection,distance};
                }
                return best;
            },null);
            const copyEventValue = (key,x,y,target) => {
                const pos = new DOMPoint(x,y).matrixTransform(workspace.getCanvas().getScreenCTM().inverse());
                B.Events.setGroup(true);
                try {
                    const block = B.serialization.blocks.append({type:name(eventBlockId(key)),x:pos.x,y:pos.y},workspace);
                    if (target && (!target.connection.isConnected() || target.connection.targetBlock()?.isShadow())) target.connection.connect(block.outputConnection);
                    block.select();
                } finally { B.Events.setGroup(false); }
            };
            class EventChip extends B.FieldLabel {
                constructor(key,label) { super('⠿ '+label,'stem-event-chip-text'); this.key=key; this.label=label; }
                positionBorderRect_() {
                    super.positionBorderRect_();
                    const rect = this.getBorderRect();
                    rect.setAttribute('rx','11');
                    rect.setAttribute('ry','11');
                }
                initView() {
                    super.initView();
                    const field = this.getSvgRoot();
                    if (!field) return;
                    this.createBorderRect_();
                    const border = this.getBorderRect();
                    border.classList.add('stem-event-chip-pill');
                    field.insertBefore(border,field.firstChild);
                    field.classList.add('stem-event-chip-display');
                    field.style.setProperty('--stem-chip-fill',palette.chip[0]);
                    field.style.setProperty('--stem-chip-border',palette.chip[2]);
                    if (readOnly || this.getSourceBlock()?.isInFlyout) return;
                    field.classList.add('stem-event-chip');
                    field.setAttribute('role','button');
                    field.setAttribute('tabindex','0');
                    field.setAttribute('aria-label','Copy event '+this.label);
                    const cloneNear = () => {
                        const r = field.getBoundingClientRect();
                        copyEventValue(this.key,r.left,r.bottom+32,null);
                    };
                    field.addEventListener('keydown',event => {
                        if (event.key !== 'Enter' && event.key !== ' ') return;
                        event.stopPropagation(); event.preventDefault(); cloneNear();
                    });
                    field.addEventListener('pointerdown',event => {
                        if (event.button !== 0) return;
                        event.preventDefault(); event.stopPropagation();
                        const ghost = document.createElement('div');
                        ghost.className = 'stem-event-chip-ghost';
                        ghost.textContent = this.label;
                        ghost.style.setProperty('--stem-chip-fill',palette.chip[0]);
                        ghost.style.setProperty('--stem-chip-border',palette.chip[2]);
                        document.body.append(ghost);
                        const id=event.pointerId, x=event.clientX, y=event.clientY;
                        let moved=false,target,clearHighlight;
                        const setTarget = next => {
                            if (target?.connection === next?.connection) return;
                            clearHighlight?.();
                            clearHighlight=null;
                            target=next;
                            if (!next) return;
                            const {block,connection}=next;
                            const shadow=connection.targetBlock()?.getSvgRoot();
                            // Zelos draws a separate outline for each empty inline input.
                            // For an occupied shadow, show exactly which value will be replaced.
                            const outline=block.pathObject?.outlines?.get(connection.getParentInput()?.name);
                            const shape=shadow || outline;
                            if (shape) {
                                shape.classList.add(shadow ? 'stem-event-drop-shadow' : 'stem-event-drop-outline');
                                clearHighlight=() => shape.classList.remove('stem-event-drop-shadow','stem-event-drop-outline');
                            } else {
                                // Other renderer shapes can use Blockly's connection indicator.
                                const svg=block.getSvgRoot();
                                svg?.classList.add('stem-event-drop-connection');
                                connection.highlight();
                                clearHighlight=() => {
                                    connection.unhighlight();
                                    svg?.classList.remove('stem-event-drop-connection');
                                };
                            }
                        };
                        const move = e => {
                            if (e.pointerId !== id) return;
                            moved ||= Math.hypot(e.clientX-x,e.clientY-y)>5;
                            ghost.style.left=e.clientX+'px';
                            ghost.style.top=e.clientY+'px';
                            setTarget(moved && host.isConnected ? eventSocket(this.key,e.clientX,e.clientY) : null);
                        };
                        const done = e => {
                            if (e.pointerId !== id) return;
                            document.removeEventListener('pointermove',move,true);
                            document.removeEventListener('pointerup',done,true);
                            document.removeEventListener('pointercancel',done,true);
                            const dest=target;
                            setTarget(null);
                            ghost.remove();
                            if (e.type !== 'pointerup' || !host.isConnected) return;
                            const rect=host.getBoundingClientRect();
                            if (!moved) { cloneNear(); return; }
                            if (e.clientX>=rect.left && e.clientX<rect.right && e.clientY>=rect.top && e.clientY<rect.bottom)
                                copyEventValue(this.key,e.clientX,e.clientY,dest);
                        };
                        move(event);
                        document.addEventListener('pointermove',move,true);
                        document.addEventListener('pointerup',done,true);
                        document.addEventListener('pointercancel',done,true);
                    });
                }
            }
            registered.forEach(spec => make(spec.id,function() {
                this.setStyle(styleName(spec.category));

                const line = this.appendDummyInput('HEADER').appendField(spec.label);
                for (const [key,label] of getEventLists(spec)) line.appendField(new EventChip(key,label));
                if (spec.id === 'when-ended') this.setTooltip(
                    'Runs once when the script duration finishes. This does not run if you leave, die or change worlds.');
                if (spec.id === 'on-item-drops') this.setTooltip(
                    'Runs when you successfully break a block. Items is empty if nothing drops. Drag a chip to copy it.');
                for (const f of spec.fields) {
                    if (['expression','player-list','position','entity','number-value','say-value','heal-target'].includes(f.kind)) continue;
                    if (f.kind === 'choice') {
                        if (f.label) line.appendField(f.label);
                        line.appendField(new B.FieldDropdown(f.choices.map(value=>[value.replaceAll('_',' '),value])),f.id);
                        if (f.suffix) line.appendField(f.suffix);
                        continue;
                    }
                    if (f.kind === 'flower') {
                        line.appendField(new B.FieldDropdown(['poppy','dandelion','blue_orchid','allium','azure_bluet','red_tulip',
                            'orange_tulip','white_tulip','pink_tulip','oxeye_daisy','cornflower','lily_of_the_valley','torchflower']
                            .map(value=>[value.replaceAll('_',' '),value])),f.id);
                        continue;
                    }
                    if (f.label) line.appendField(f.label);
                    line.appendField(field(f),f.id);
                    if (f.suffix) line.appendField(f.suffix);
                }
                if (spec.id === 'set-player-list') this.setTooltip('This list belongs to this event run. Set it before a loop reads it.');
                if (spec.fields.some(f => f.kind === 'position'))
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('at');
                if (spec.fields.some(f => f.kind === 'number-value')) {
                    this.appendValueInput('NUMBER').setCheck('StemcraftNumber');
                    if (spec.id === 'heal') {
                        this.appendDummyInput().appendField('hearts for').appendField(new B.FieldDropdown([
                            ['current target','current'],['me','owner']
                        ]),'who');
                        this.setTooltip('Choose me to heal yourself. Current target follows the event; inside a player loop it is the player being processed.');
                    }
                }
                if (spec.fields.some(f => f.kind === 'say-value')) {
                    this.appendValueInput('MESSAGE').setCheck(['StemcraftText','StemcraftNumber','StemcraftPosition','StemcraftList',
                        'StemcraftReporter','StemcraftEntity','StemcraftPlayer','StemcraftCategory','StemcraftLiteral','Boolean']);
                    this.setTooltip('Show a message or the value of a connected block in the player’s chat.');
                }
                if (spec.fields.some(f => f.kind === 'entity'))
                    this.appendValueInput('ENTITY').setCheck('StemcraftEntity').appendField('hearts of damage to');
                if (spec.id === 'give-effect') this.setTooltip(
                    'Give the current player a power. Inside a player loop, give it to each player.');
                if (spec.id === 'spawn-mob') this.setTooltip(
                    'Spawn a passive mob near you. Limit: 12 in 30 seconds and 12 nearby per player.');
                if (spec.id === 'on-damage') this.setTooltip(
                    'Damage from a mob or player. Damage measures the incoming hearts after your armour.');
                if (spec.fields.some(f => f.kind === 'player-list')) {
                    const input = this.appendValueInput('LIST').setCheck('StemcraftList');
                    if (spec.id === 'set-player-list') input.appendField('to');
                }
                if (spec.fields.some(f => f.kind === 'expression'))
                    this.appendValueInput('TEST').setCheck('Boolean');
                if (spec.children) {
                    const body = this.appendStatementInput('DO').setCheck('StemcraftStatement');
                    if (spec.id === 'if-expression') body.appendField('then');
                }
                if (hat(spec)) {
                    this.hat = 'cap';
                    this.saveExtraState = function() { return this.stemLegacyCap == null ? null : {legacyCap:this.stemLegacyCap}; };
                    this.loadExtraState = function(state) { this.stemLegacyCap = state.legacyCap; };
                } else {
                    this.setPreviousStatement(true,'StemcraftStatement');
                    this.setNextStatement(true,'StemcraftStatement');
                }
                this.setInputsInline(true);
            }));
            for (const op of ['and','or']) make(op,function() {
                this.appendValueInput('LEFT').setCheck('Boolean');
                this.appendValueInput('RIGHT').setCheck('Boolean').appendField(op);
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });
            for (const op of ['is','category']) make(op,function() {
                this.appendValueInput('SOURCE').setCheck('StemcraftReporter');
                this.appendValueInput('VALUE').setCheck(op === 'is' ? 'StemcraftLiteral' : 'StemcraftCategory')
                    .appendField(op === 'is' ? '=' : 'matches');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });
            for (const [source,reporter] of reporters) make('reporter-'+source,function() {
                this.appendDummyInput().appendField(reporter.label);
                this.setOutput(true,reporter.kind === 'number' ? 'StemcraftNumber' : 'StemcraftReporter');
                if (reporter.tooltip) this.setTooltip(reporter.tooltip);
                this.setStyle(styleName('reporter'));
            });
            const equality = [['=','eq'],['≠','ne']];
            const relations = [['<','lt'],['≤','lte'],...equality,['≥','gte'],['>','gt']];
            make('not',function() {
                this.appendValueInput('LEFT').setCheck('Boolean').appendField('not');
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });
            make('position-compare',function() {
                this.appendValueInput('LEFT').setCheck('StemcraftPosition');
                this.appendValueInput('RIGHT').setCheck('StemcraftPosition')
                    .appendField(new B.FieldDropdown(equality),'RELATION');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
                this.setTooltip('Compares all three coordinates of two positions.');
            });
            if ([...reporters.values()].some(r => r.kind === 'number')) {
                make('number-compare',function() {
                    this.appendValueInput('LEFT').setCheck('StemcraftNumber');
                    this.appendValueInput('RIGHT').setCheck('StemcraftNumber').appendField(new B.FieldDropdown(relations),'RELATION');
                    this.setOutput(true,'Boolean');
                    this.setInputsInline(true);
                    this.setStyle(styleName('condition'));
                });
                make('number',function() {
                    this.appendDummyInput().appendField(new B.FieldNumber(4,-100000,100000),'NUMBER');
                    this.setOutput(true,'StemcraftNumber');
                    this.setStyle(styleName('literal'));
                });
            }
            make('round',function() {
                this.appendValueInput('NUMBER').setCheck('StemcraftNumber').appendField('round')
                    .appendField(new B.FieldDropdown([['to nearest','nearest'],['up','up'],['down','down']]),'MODE');
                this.setOutput(true,'StemcraftNumber');
                this.setTooltip('Round to a whole number. For example, down from −1.4 gives −2.');
            });
            make('arithmetic',function() {
                this.appendValueInput('LEFT').setCheck('StemcraftNumber');
                this.appendValueInput('RIGHT').setCheck('StemcraftNumber').appendField(new B.FieldDropdown(
                    [['+','add'],['−','subtract'],['×','multiply'],['÷','divide'],['remainder','remainder']]),'OP');
                this.setInputsInline(true); this.setOutput(true,'StemcraftNumber');
                this.setTooltip('Do maths with two numbers. Division or remainder by zero has no value.');
            });
            for (const [id,label,output] of [['has-item','inventory has','Boolean'],['item-count','count in inventory','StemcraftNumber']]) {
                make(id,function() {
                    this.appendDummyInput().appendField(label).appendField(textField('apple','item ID such as apple or stemcraft:apple_pie.'),'ITEM');
                    this.setOutput(true,output);
                    this.setTooltip('Checks the current player’s hotbar, backpack and off hand, not equipped armour. Use a Minecraft or STEMCraft item ID.');
                });
            }
            make('held-item',function() {
                this.appendDummyInput().appendField('item ID in')
                    .appendField(new B.FieldDropdown([['main hand','main'],['off hand','off']]),'HAND');
                this.setOutput(true,'StemcraftText');
                this.setTooltip('The current player’s held item ID, such as minecraft:apple or stemcraft:apple_pie. An empty hand gives minecraft:air.');
            });
            make('world-detail',function() {
                this.appendDummyInput().appendField(new B.FieldDropdown(
                    [['world name','name'],['dimension','dimension'],['biome here','biome'],['weather','weather']]),'DETAIL');
                this.setOutput(true,'StemcraftText');
                this.setTooltip('Reads details from the current player’s world. Biome uses the player’s current position.');
            });
            make('world-time',function() {
                this.appendDummyInput().appendField('world time in ticks');
                this.setOutput(true,'StemcraftNumber');
                this.setTooltip('Time of day, from 0 to 23999 ticks. Noon is 6000 and midnight is 18000.');
            });
            make('literal',function() {
                this.appendDummyInput().appendField(textField('gravel','One Minecraft material ID, such as gravel.'),'TEXT');
                this.setOutput(true,'StemcraftLiteral');
                this.setStyle(styleName('literal'));
            });

            make('text',function() {
                this.appendDummyInput().appendField(new B.FieldTextInput('iron_ore', value => value.slice(0,100)),'TEXT');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('values'));
            });
            make('current-player',function() {
                this.appendDummyInput().appendField('current player');
                this.setOutput(true,'StemcraftPlayer');
                this.setTooltip('The player in the current loop, or the player who started the script outside a loop.');
                this.setStyle(styleName('target'));
            });
            for (const property of ['name','type']) make('object-'+property,function() {
                this.appendValueInput('OBJECT').setCheck(['StemcraftBlock','StemcraftItem','StemcraftPlayer','StemcraftEntity'])
                    .appendField(property+' of');
                this.setOutput(true,'StemcraftText');
                this.setTooltip(property==='type'
                    ? 'Reads block, player or mob.'
                    : 'Reads the block’s Minecraft name, a player’s username, or a mob’s custom name or Minecraft name.');
                this.setStyle(styleName('values'));
            });
            make('text-equals',function() {
                this.appendValueInput('LEFT').setCheck('StemcraftText');
                this.appendValueInput('RIGHT').setCheck('StemcraftText')
                    .appendField('text').appendField(new B.FieldDropdown(equality),'RELATION');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });

            make('category-value',function() {
                this.appendDummyInput().appendField('category')
                    .appendField(textField('#ore','A category such as #ore or #logs. This is not a list.'),'TEXT');
                this.setOutput(true,'StemcraftCategory');
                this.setStyle(styleName('literal'));
            });

            const eventLists = new Map(registered.flatMap(getEventLists));
            for (const [key,label] of eventLists) make(eventBlockId(key),function() {
                this.appendDummyInput().appendField(label);
                this.setOutput(true,eventOutputs(key));
                this.setStyle(styleName('chip'));
                this.setTooltip('Copied from the event. It reads this event’s '+label.toLowerCase()+'.');
            });
            if (eventLists.has('damager')) make('entity-kind',function() {
                this.appendValueInput('ENTITY').setCheck('StemcraftEntity');
                this.appendDummyInput().appendField('is')
                    .appendField(new B.FieldDropdown([['a mob','mob'],['a player','player']]),'KIND');
                this.setOutput(true,'Boolean'); this.setInputsInline(true); this.setStyle(styleName('condition'));
            });
            const hasPlayerLists = registered.some(s => s.fields.some(f => f.kind === 'player-list'));
            if (hasPlayerLists) {
                make('named-list',function() {
                    this.appendDummyInput().appendField('list').appendField(textField('nearby','Use the same name as in set list.'),'NAME');
                    this.setOutput(true,'StemcraftList');
                    this.setStyle(styleName('list'));
                });
                make('players-in-range',function() {
                    this.appendDummyInput().appendField(new B.FieldDropdown([['players','all'],['other players','others']]),'WHO')
                        .appendField('within').appendField(new B.FieldNumber(5,1,12,1),'RADIUS').appendField('blocks');
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('of');
                    this.setInputsInline(true);
                    this.setOutput(true,'StemcraftList');
                    this.setTooltip('“Other players” leaves out the player who started the script.');
                    this.setStyle(styleName('target'));
                });
                make('player-position',function() {
                    this.appendDummyInput().appendField('position of')
                        .appendField(new B.FieldDropdown([['current player','player'],['player who started the script','owner']]),'WHO');
                    this.setOutput(true,'StemcraftPosition');
                    this.setStyle(styleName('literal'));
                });
                make('coordinates',function() {
                    const line = this.appendDummyInput().appendField('position');
                    for (const axis of ['x','y','z']) {
                        const max = axis === 'y' ? 2048 : 30000000;
                        line.appendField(axis).appendField(new B.FieldNumber(axis === 'y' ? 64 : 0,-max,max),axis.toUpperCase());
                    }
                    this.setTooltip('Coordinates in the script owner’s world.');
                    this.setOutput(true,'StemcraftPosition');
                    this.setStyle(styleName('literal'));
                });
            }

            if (hasPlayerLists) {
                make('coordinate',function() {
                    this.appendDummyInput().appendField(new B.FieldDropdown([['X','x'],['Y','y'],['Z','z']]),'AXIS');
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('of');
                    this.setInputsInline(true); this.setOutput(true,'StemcraftNumber'); this.setStyle(styleName('values'));
                });
                make('distance',function() {
                    this.appendValueInput('LEFT').setCheck('StemcraftPosition').appendField('distance from');
                    this.appendValueInput('RIGHT').setCheck('StemcraftPosition').appendField('to');
                    this.setInputsInline(true); this.setOutput(true,'StemcraftNumber');
                    this.setTooltip('Straight-line distance in blocks between two positions.');
                });
                make('offset-position',function() {
                    this.appendValueInput('BASE').setCheck('StemcraftPosition').appendField('offset');
                    const line=this.appendDummyInput().appendField('by');
                    for (const axis of ['x','y','z'])
                        line.appendField(axis).appendField(new B.FieldNumber(0,-64,64),axis.toUpperCase());
                    this.setInputsInline(true); this.setOutput(true,'StemcraftPosition'); this.setStyle(styleName('values'));
                });
            }
            const toolBlock = (id,fields,inputs) => ({kind:'block',type:name(id),...(fields ? {fields} : {}),...(inputs ? {inputs} : {})});
            const shadowLiteral = (text,kind='literal') => ({shadow:{type:name(kind),fields:{TEXT:text}}});
            const numberShadow = number => ({shadow:{type:name('number'),fields:{NUMBER:number}}});
            const hasNumbers = [...reporters.values()].some(r => r.kind === 'number');
            const toolOptions = Object.entries({event:'Events',control:'Control',condition:'Logic',math:'Maths',target:'Players',inventory:'Inventory',
                    world:'World',positions:'Positions',list:'Lists',values:'Values',action:'Actions'})
                .map(([kind,label]) => {
                    let contents = registered.filter(s => s.category === kind).map(spec => spec.id==='say'
                        ? toolBlock(spec.id,null,{MESSAGE:shadowLiteral('Power activated!','text')})
                        : spec.id === 'heal'
                            ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                        : spec.id === 'spawn-mob'
                            ? toolBlock(spec.id,null,{POSITION:{shadow:{type:name('player-position'),fields:{WHO:'owner'}}}})
                            : toolBlock(spec.id));
                    if (kind === 'target' && hasPlayerLists) contents.push(toolBlock('players-in-range'),toolBlock('player-position'));
                    if (kind === 'inventory') contents.push(toolBlock('has-item'),toolBlock('item-count'),toolBlock('held-item'));
                    if (kind === 'world') contents.push(toolBlock('world-detail'),toolBlock('world-time'));
                    if (kind === 'math' && hasNumbers) contents.push(toolBlock('number',{NUMBER:4}),
                        toolBlock('arithmetic',null,{LEFT:numberShadow(4),RIGHT:numberShadow(2)}),
                        toolBlock('round',null,{NUMBER:numberShadow(3.6)}));
                    if (kind === 'target') contents.push(toolBlock('current-player'));
                    if (kind === 'list' && hasPlayerLists) contents.push(toolBlock('named-list'));
                    if (kind === 'positions' && hasPlayerLists) contents.push(toolBlock('coordinates'),toolBlock('coordinate'),
                        toolBlock('offset-position'),toolBlock('distance'),toolBlock('position-compare'));
                    for (const [id,reporter] of reporters) if ((reporter.category || 'values') === kind)
                        contents.push(toolBlock('reporter-'+id));
                    if (kind === 'condition' && eventLists.has('damager')) contents.push(toolBlock('entity-kind'));
                    if (kind === 'condition') contents = contents.concat(
                        [{kind:'sep',gap:12}, toolBlock('and'),toolBlock('or'),toolBlock('not'),
                         ...(hasNumbers ? [toolBlock('number-compare',{RELATION:'lt'},{RIGHT:numberShadow(4)})] : []),
                         toolBlock('text-equals',null,{RIGHT:shadowLiteral('iron_ore','text')}),
                         toolBlock('category',null,{VALUE:shadowLiteral('#ore','category-value')})]);
                    if (kind === 'values') contents = contents.concat(
                        [toolBlock('object-name'),toolBlock('object-type')],
                         toolBlock('text',{TEXT:'iron_ore'}), toolBlock('category-value',{TEXT:'#ore'}));
                    return {kind:'category',name:label,category:kind,colour:categoryColour(kind),contents};
                }).filter(category => category.contents.length);

            for (const {category,contents} of toolOptions) {
                for (const block of contents) if (block.kind === 'block') categoryByType.set(block.type,category);
            }
            workspace = B.inject(host, {
                renderer:'zelos', theme:getTheme(B), readOnly, toolbox:readOnly ? undefined :
                    {kind:'categoryToolbox',contents:toolOptions.map(({category,...option}) => option)},
                media:'/assets/vendor/blockly/media/', sounds:false, trashcan:false,
                grid:{spacing:24,length:2,colour:'#d2d3d8',snap:false},
                move:{scrollbars:true,drag:true,wheel:true},
                zoom:{controls:true,wheel:false,startScale:0.84,minScale:0.45,maxScale:1.6,scaleSpeed:1.15}
            });
            host.classList.add('has-blockly');
            const toolbox = workspace.getToolbox();
            toolbox?.getToolboxItems().forEach((item,index) => {
                const row = item.getDiv();
                const label = row?.querySelector('.blocklyToolboxCategoryLabel');
                if (!label?.parentElement) return;
                const circle = document.createElement('span');
                circle.className = 'scratch-category-dot';
                circle.setAttribute('aria-hidden','true');
                circle.style.backgroundColor = toolOptions[index].colour;
                label.before(circle);
                label.parentElement.classList.add('scratch-category-content');
            });
            // The flyout stays open on a wide workspace, like Scratch. Keep saved scripts
            // clear of that flyout, while leaving narrow or read-only views uncluttered.
            const showFlyout = !readOnly && host.clientWidth >= 650 && toolOptions.length > 0;
            if (showFlyout) toolbox?.selectItemByPosition(0);
            if (chooseEvent && toolbox) chooseEvent.onclick = () => {
                const index = toolOptions.findIndex(category => category.name === 'Events');
                toolbox.selectItemByPosition(index < 0 ? 0 : index);
                chooseEvent.hidden = true;
                toolbox.getToolboxItems()[index < 0 ? 0 : index]?.getDiv()?.querySelector('[role=treeitem]')?.focus();
            };
            if (undo) undo.onclick = () => {
                workspace.undo(false);
                sync();
            };

            const fromPosition = value => {
                if (value.kind==='coordinates') return {type:name('coordinates'),fields:{X:value.x,Y:value.y,Z:value.z}};
                if (value.kind==='offset') return {type:name('offset-position'),fields:{X:value.x,Y:value.y,Z:value.z},
                    inputs:{BASE:{block:fromPosition(value.base)}}};
                if (value.kind==='from' || value.kind==='to') return {type:name(eventBlockId(value.kind))};
                return {type:name('player-position'),fields:{WHO:value.kind}};
            };
            const fromNumber = value => {
                if (typeof value==='number') return numberShadow(value);
                if (value.reporter==='item-count') return {block:{type:name('item-count'),fields:{ITEM:value.material}}};
                if (value.reporter==='world-time') return {block:{type:name('world-time')}};
                if (value.reporter==='round') return {block:{type:name('round'),fields:{MODE:value.mode},inputs:{NUMBER:fromNumber(value.value)}}};
                if (value.reporter==='arithmetic') return {block:{type:name('arithmetic'),fields:{OP:value.operator},
                    inputs:{LEFT:fromNumber(value.left),RIGHT:fromNumber(value.right)}}};
                if (value.reporter==='distance') return {block:{type:name('distance'),
                    inputs:{LEFT:{block:fromPosition(value.left)},RIGHT:{block:fromPosition(value.right)}}}};
                if (value.reporter==='coordinate') return {block:{type:name('coordinate'),fields:{AXIS:value.axis},
                    inputs:{POSITION:{block:fromPosition(value.position)}}}};
                return {block:{type:name(['damage','applied-damage'].includes(value.reporter) ? eventBlockId(value.reporter) : 'reporter-'+value.reporter)}};
            };
            const fromText = value => {
                if (typeof value==='string') return shadowLiteral(value,'text');
                if (value.property==='event' && value.kind==='cause') return {block:{type:name(eventBlockId('cause'))}};
                if (value.property==='held-item') return {block:{type:name('held-item'),fields:{HAND:value.kind}}};
                if (value.property==='world') return {block:{type:name('world-detail'),fields:{DETAIL:value.kind}}};
                return {block:{type:name('object-'+value.property),
                    inputs:{OBJECT:{block:{type:name(value.kind==='player' ? 'current-player' : eventBlockId(value.kind))}}}}};
            };
            const fromExpr = expr => {
                if (expr?.op === 'has-item') return {type:name(expr.op),fields:{ITEM:expr.material}};
                if (expr?.op === 'text-equals') return {type:name(expr.op),fields:{RELATION:expr.relation || 'eq'},
                    inputs:{LEFT:fromText(expr.left),RIGHT:fromText(expr.right)}};
                if (expr?.op === 'position-compare') return {type:name(expr.op),fields:{RELATION:expr.relation},
                    inputs:{LEFT:{block:fromPosition(expr.left)},RIGHT:{block:fromPosition(expr.right)}}};
                if (expr?.op === 'not') return {type:name(expr.op),inputs:{LEFT:{block:fromExpr(expr.left)}}};
                if (expr?.op === 'entity-kind') return {type:name('entity-kind'),fields:{KIND:expr.value},
                    inputs:{ENTITY:{block:{type:name(eventBlockId(expr.entity.kind))}}}};
                if (expr?.op === 'number-compare') return {type:name(expr.op),fields:{RELATION:expr.relation},inputs:{
                    LEFT:fromNumber(expr.left),RIGHT:fromNumber(expr.right)
                }};
                if (!['and','or','is','category'].includes(expr?.op))
                    throw new Error('An existing condition contains an unsupported operator.');
                return ['and','or'].includes(expr.op) ? {type:name(expr.op),inputs:{
                    LEFT:{block:fromExpr(expr.left)},RIGHT:{block:fromExpr(expr.right)}
                }} : {type:name(expr.op),inputs:{
                    SOURCE:{block:{type:name(['block','tool','event-block','event-tool'].includes(expr.source)
                        ? eventBlockId(expr.source.replace(/^event-/,'')) : 'reporter-'+expr.source)}},
                    VALUE:shadowLiteral(expr.value,expr.op === 'category' ? 'category-value' : 'literal')
                }};
            };
            const fromPlayerList = value => {
                if (value?.kind === 'event-list') return {type:name('event-list-'+value.name)};
                if (value?.kind === 'list') return {type:name('named-list'),fields:{NAME:value.name}};
                const centre=fromPosition(value.position);
                return {type:name('players-in-range'),fields:{WHO:value['exclude-owner'] ? 'others':'all',RADIUS:value.radius},
                    inputs:{POSITION:{block:centre}}};
            };
            const fromMessage = value => {
                if (typeof value === 'string') return shadowLiteral(value,'text');
                const body = value.value;
                switch (value.kind) {
                    case 'text': return fromText(body);
                    case 'number': return fromNumber(body);
                    case 'position': return {block:fromPosition(body)};
                    case 'condition': return {block:fromExpr(body)};
                    case 'list-value': return {block:fromPlayerList(body)};
                    case 'object': return {block:{type:name(body.kind==='player' ? 'current-player' : eventBlockId(body.kind))}};
                    case 'entry-material': return {block:{type:name('reporter-entry-material')}};
                    case 'category': return shadowLiteral(body,'category-value');
                    case 'literal': return shadowLiteral(body,'literal');
                    default: throw new Error('This message contains an unsupported value.');
                }
            };
            const fromList = (nodes,index=0) => {
                const node = nodes[index];
                if (!node) return null;
                const spec = byId.get(node.type);
                if (!spec) throw new Error('An existing rule uses an unsupported block: ' + node.type + '.');
                const out = {type:name(node.type),fields:{},inputs:{}};
                for (const f of spec.fields) {
                    if (f.kind === 'expression') out.inputs.TEST = {block:fromExpr(node[f.id])};
                    else if (f.kind === 'player-list') out.inputs.LIST = {block:fromPlayerList(node[f.id])};
                    else if (f.kind === 'position') out.inputs.POSITION = {block:fromPosition(node[f.id])};
                    else if (f.kind === 'entity') out.inputs.ENTITY = {block:{type:name(eventBlockId(node[f.id].kind))}};
                    else if (f.kind === 'number-value') out.inputs.NUMBER = fromNumber(node[f.id]);
                    else if (f.kind === 'say-value') out.inputs.MESSAGE = fromMessage(node[f.id]);
                    else out.fields[f.id] = node[f.id] ?? f.initial;
                }
                if (node.children?.length) out.inputs.DO = {block:fromList(node.children)};
                if (node['legacy-cap'] != null) out.extraState = {legacyCap:node['legacy-cap']};
                const next = hat(spec) ? null : fromList(nodes,index+1);
                if (next) out.next = {block:next};
                return out;
            };

            let y = 30;
            B.Events.disable();
            try {
                for (const node of lifetime.children || []) {
                    const data = fromList([node]);
                    const top = B.serialization.blocks.append({...data,x:32,y},workspace);
                    y += top.getHeightWidth().height + 44;
                }
                workspace.clearUndo();
            } finally {
                B.Events.enable();
            }

            const idOf = type => type.startsWith(prefix) ? type.slice(prefix.length).replace(/_/g,'-') : '';
            const linked = (block,key) => block.getInputTargetBlock(key);
            const toPosition = (block,depth=1) => {
                if (!block || depth>4) throw new Error('Connect a position with at most three offsets.');
                const type=idOf(block.type);
                const coords=()=>({x:block.getFieldValue('X'),y:block.getFieldValue('Y'),z:block.getFieldValue('Z')});
                if (type==='coordinates') return {kind:'coordinates',...coords()};
                if (type==='offset-position') return {kind:'offset',...coords(),base:toPosition(linked(block,'BASE'),depth+1)};
                if (type==='player-position') return {kind:block.getFieldValue('WHO')};
                if (type==='event-value-from' || type==='event-value-to') return {kind:type.slice('event-value-'.length)};
                throw new Error('Connect a position.');
            };
            const toEntity = block => {
                if (idOf(block?.type || '') !== 'event-value-damager') throw new Error('Connect an entity, such as Damager.');
                return {kind:'damager'};
            };
            const itemId = b => {
                const material=b.getFieldValue('ITEM').trim().toLowerCase().replace(/^minecraft:/,'');
                if (!/^(?:[a-z0-9_]{1,64}|stemcraft:[a-z0-9_][a-z0-9_-]{0,63})$/.test(material)) throw new Error('Use a item ID such as apple or stemcraft:apple_pie.');
                return material;
            };
            const toNumber = (b,depth=1) => {
                if (depth>7) throw new Error('Use at most seven nested maths blocks.');
                const kind=idOf(b?.type || '');
                if (kind==='number') return b.getFieldValue('NUMBER');
                if (kind==='world-time') return {reporter:kind};
                if (kind==='item-count') return {reporter:kind,material:itemId(b)};
                if (kind==='round') return {reporter:kind,mode:b.getFieldValue('MODE'),value:toNumber(linked(b,'NUMBER'),depth+1)};
                if (kind==='arithmetic') return {reporter:kind,operator:b.getFieldValue('OP'),
                    left:toNumber(linked(b,'LEFT'),depth+1),right:toNumber(linked(b,'RIGHT'),depth+1)};
                if (kind==='distance') return {reporter:kind,left:toPosition(linked(b,'LEFT')),right:toPosition(linked(b,'RIGHT'))};
                if (kind==='coordinate') return {reporter:'coordinate',axis:b.getFieldValue('AXIS'),position:toPosition(linked(b,'POSITION'))};
                if (['event-value-damage','event-value-applied-damage'].includes(kind))
                    return {reporter:kind.slice('event-value-'.length)};
                const reporter=kind.replace(/^reporter-/, '');
                if (reporters.get(reporter)?.kind==='number') return {reporter};
                throw new Error('Connect a number or a value such as Damage.');
            };
            const toText = block => {
                const id=idOf(block?.type || '');
                if (id==='text') return block.getFieldValue('TEXT');
                if (id==='event-value-cause') return {property:'event',kind:'cause'};
                if (id==='held-item') return {property:id,kind:block.getFieldValue('HAND')};
                if (id==='world-detail') return {property:'world',kind:block.getFieldValue('DETAIL')};
                if (id==='object-name' || id==='object-type') {
                    const source=idOf(linked(block,'OBJECT')?.type || '');
                    const kind=({'event-value-block':'block','event-value-tool':'tool','current-player':'player','event-value-damager':'damager'})[source];
                    if (kind) return {property:id.slice(7),kind};
                    throw new Error('Connect a block, item, player or mob to '+id.slice(7)+' of.');
                }
                throw new Error('Connect text, a name or a type to both sides of the text comparison.');
            };
            const toExpr = (block,depth=1) => {
                if (!block) throw new Error('Snap a comparison into each open logic socket.');
                if (depth > 7) throw new Error('There are too many nested logic blocks.');
                const op = idOf(block.type);
                if (op === 'has-item') return {op,material:itemId(block)};
                if (op === 'and' || op === 'or') return {op,
                    left:toExpr(linked(block,'LEFT'),depth+1),right:toExpr(linked(block,'RIGHT'),depth+1)};
                if (op === 'not') return {op,left:toExpr(linked(block,'LEFT'),depth+1)};
                if (op === 'position-compare') return {op,relation:block.getFieldValue('RELATION'),
                    left:toPosition(linked(block,'LEFT')),right:toPosition(linked(block,'RIGHT'))};
                if (op === 'text-equals') return {op,relation:block.getFieldValue('RELATION'),
                    left:toText(linked(block,'LEFT')),right:toText(linked(block,'RIGHT'))};
                if (op === 'entity-kind') return {op,entity:toEntity(linked(block,'ENTITY')),value:block.getFieldValue('KIND')};
                if (op === 'number-compare') return {op,relation:block.getFieldValue('RELATION'),
                    left:toNumber(linked(block,'LEFT')),right:toNumber(linked(block,'RIGHT'))};
                if (op !== 'is' && op !== 'category') throw new Error('Use a comparison in this logic socket.');
                const sourceType=idOf(linked(block,'SOURCE')?.type || '');
                const source=['event-value-block','event-value-tool'].includes(sourceType)
                    ? sourceType.replace('event-value-','event-') : sourceType.replace(/^reporter-/,'');
                const literal = linked(block,'VALUE');
                const expected = op === 'category' ? 'category-value' : 'literal';
                if ((!['event-block','event-tool'].includes(source) && !reporters.has(source)) || idOf(literal?.type || '') !== expected)
                    throw new Error(op === 'category' ? 'Add a Minecraft value on the left and a category on the right.'
                        : 'Add a Minecraft value on the left and one material on the right.');
                const value = literal.getFieldValue('TEXT').trim();
                if (!value || (op === 'category') !== value.startsWith('#'))
                    throw new Error(op === 'category' ? 'Use a #category such as #ore in this comparison.' : 'Use a Minecraft ID, such as gravel, for equality.');
                return {op,source,value};
            };
            const listName = raw => {
                const text = raw.trim();
                if (!/^[a-zA-Z][a-zA-Z0-9_]{0,23}$/.test(text))
                    throw new Error('Use a list name like nearby or team_1 (up to 24 letters, numbers or underscores).');
                return text.toLowerCase();
            };
            const toPlayerList = block => {
                const kind = idOf(block?.type || '');
                if (kind.startsWith('event-list-')) return {kind:'event-list',name:kind.slice('event-list-'.length)};
                if (kind === 'named-list') return {kind:'list',name:listName(block.getFieldValue('NAME'))};
                if (kind !== 'players-in-range') throw new Error('Connect a list.');
                const position=toPosition(linked(block,'POSITION'));
                return {kind,radius:block.getFieldValue('RADIUS'),'exclude-owner':block.getFieldValue('WHO')==='others',position};
            };
            const toMessage = block => {
                const id=idOf(block?.type || '');
                const checks=block?.outputConnection?.getCheck() || [];
                const typed=(kind,value)=>({kind,value});
                if (!block) throw new Error('Type a message or connect a value to say.');
                if (id==='text') {
                    const text=toText(block);
                    if (text.trim()) return text;
                    throw new Error('Type a message or connect a value to say.');
                }
                if (id==='category-value' || id==='literal') {
                    const text=block.getFieldValue('TEXT').trim();
                    if (!text || text.length>80) throw new Error('Use a short Minecraft ID or category.');
                    return typed(id==='category-value' ? 'category':'literal',text);
                }
                if (id==='reporter-entry-material') return typed('entry-material',true);
                const objects={'event-value-block':'block','event-value-tool':'tool','current-player':'player','event-value-damager':'damager'};
                if (Object.hasOwn(objects,id)) return typed('object',{kind:objects[id],property:'name'});
                if (checks.includes('StemcraftText')) return typed('text',toText(block));
                if (checks.includes('StemcraftNumber')) return typed('number',toNumber(block));
                if (checks.includes('StemcraftPosition')) return typed('position',toPosition(block));
                if (checks.includes('StemcraftList')) return typed('list-value',toPlayerList(block));
                if (checks.includes('Boolean')) return typed('condition',toExpr(block));
                throw new Error('Connect a value to say.');
            };
            const sync = () => {
                let count = 1;
                const warnings = [];
                const warnBlock = (block,message) => {
                    if (block.stemContextWarning !== message) {
                        block.stemContextWarning = message;
                        block.setWarningText(message,'stemcraft-context');
                    }
                };
                const markValues = (block,context,entry,events) => {
                    if (!block) return;
                    const id=idOf(block.type);
                    const reporter=reporters.get(id.replace(/^reporter-/, ''));
                    const carried=id.match(/^event-(?:value|list)-(.+)$/);
                    const unavailable=carried && !Object.hasOwn(events,carried[1]);
                    const mismatch = reporter?.['entry-types'] && !reporter['entry-types'].includes(entry)
                        && (reporter['entry-types'][0] !== 'player' || (entry && entry !== 'unknown'));
                    const message = unavailable ? 'This chip needs an event with the same value.' : mismatch ? (reporter.warning || 'Player health needs a player, not a block or item.')
                        : reporter?.contexts && !reporter.contexts.includes(context) ? reporter.warning : null;
                    warnBlock(block,message);
                    if (message) warnings.push(message);
                    block.getChildren(false).forEach(child => markValues(child,context,entry,events));
                };
                const mark = (first, context, ancestors = [], events={}, locals=new Map(), entry=null) => {
                    for (let block=first; block; block=block.getNextBlock()) {
                        const spec = byId.get(idOf(block.type));
                        if (!spec) continue;
                        const mismatch = !spec.contexts.includes(context);
                        let message = mismatch ? (context === rootContext
                            ? 'Put this block under an event.' : spec['context-warning'])
                            : (ancestors.includes(spec.id) && spec['nested-warning'] || null);
                        if (spec.id === 'scale-entry-count' && entry !== 'item') message='Use this inside a loop over items.';
                        for (const socket of ['TEST','POSITION','NUMBER','ENTITY','MESSAGE']) markValues(linked(block,socket),context,entry,events);
                        if (message && context !== rootContext) warnings.push(message);
                        const list = linked(block,'LIST');
                        let childEntry = entry;
                        if (list) {
                            const source=idOf(list.type);
                            let type='player';
                            let problem=null;
                            if (source === 'named-list') type=locals.get(list.getFieldValue('NAME').trim().toLowerCase()) || 'unknown';
                            if (source.startsWith('event-list-')) {
                                const name=source.slice('event-list-'.length);
                                type=name === 'items' ? 'item' : 'block';
                                if (!Object.hasOwn(events,name)) problem='“'+name+'” is not available from this event.';
                            }
                            warnBlock(list,problem);
                            list.getSvgRoot()?.classList.toggle('stem-invalid-value',!!problem);
                            if (problem) { warnings.push(problem); message ||= problem; }
                            if (idOf(list.type)==='players-in-range') markValues(linked(list,'POSITION'),context,entry,events);
                            if (spec.id === 'set-player-list') locals.set(block.getFieldValue('name').trim().toLowerCase(),type);
                            else childEntry=type;
                        }
                        warnBlock(block,message);
                        if (spec.children) mark(linked(block,'DO'),spec['inherits-context'] ? context : spec.children,
                            [...ancestors,spec.id],hat(spec) ? (spec.id==='on-item-drops' ? {...spec['event-values'],blocks:'Blocks'} : spec['event-values']) : events,
                            new Map(locals),childEntry);
                    }
                };
                const toList = (first,context,depth) => {
                    const out = [];
                    for (let block=first; block; block=block.getNextBlock()) {
                        const type = idOf(block.type);
                        const spec = byId.get(type);
                        if (!spec || (context === rootContext && !hat(spec)))
                            throw new Error('“' + (spec?.label || 'This loose block') + '” needs to be inside an event.');
                        if (++count > Number(opts['max-blocks'] || 24) || depth > Number(opts['max-depth'] || 6))
                            throw new Error('This script has reached its block limit.');
                        const node = {type};
                        for (const f of spec.fields) {
                            if (f.kind === 'expression') node[f.id] = toExpr(linked(block,'TEST'));
                            else if (f.kind === 'player-list') node[f.id] = toPlayerList(linked(block,'LIST'));
                            else if (f.kind === 'position') node[f.id] = toPosition(linked(block,'POSITION'));
                            else if (f.kind === 'entity') node[f.id] = toEntity(linked(block,'ENTITY'));
                            else if (f.kind === 'number-value') node[f.id] = toNumber(linked(block,'NUMBER'));
                            else if (f.kind === 'say-value') node[f.id] = toMessage(linked(block,'MESSAGE'));
                            else if (f.kind === 'list-name') node[f.id] = listName(block.getFieldValue(f.id));
                            else node[f.id] = block.getFieldValue(f.id);
                        }
                        if (spec.children) {
                            const child = linked(block,'DO');
                            if (!child && !hat(spec)) throw new Error('Add at least one block inside “' + spec.label + '”.');
                            node.children = toList(child,spec['inherits-context'] ? context : spec.children,depth+1);
                        }
                        if (block.stemLegacyCap != null) node['legacy-cap'] = block.stemLegacyCap;
                        out.push(node);
                    }
                    return out;
                };
                try {
                    const tops = workspace.getTopBlocks(true);
                    if (undo) undo.disabled = !workspace.getUndoStack().length;
                    if (chooseEvent) chooseEvent.hidden = tops.some(block => byId.get(idOf(block.type))?.contexts.includes(rootContext));
                    tops.forEach(block => mark(block, rootContext));
                    const children = tops.flatMap(block => toList(block,rootContext,2));
                    input.value = JSON.stringify([{...lifetime,children}]);
                    delete input.dataset.rulesError;
                    status.classList.remove('is-error');
                    status.textContent = warnings.length ? '⚠ ' + warnings[0] + ' The script won’t run until this is fixed.' : '';
                    status.hidden = !warnings.length;
                    return '';
                } catch (error) {
                    return showError(error.message);
                }
            };
            const revealScript = () => requestAnimationFrame(() => {
                const flyout = workspace?.getFlyout();
                if (!host.isConnected || !flyout?.isVisible() || host.clientWidth < 650 || workspace.isDragging()) return;
                const roots = workspace.getTopBlocks(false);
                if (!roots.length) return;
                const visibleLeft = host.getBoundingClientRect().left + (toolbox?.getWidth() || 0) + flyout.getWidth() + 22;
                const scriptLeft = Math.min(...roots.map(block => block.getSvgRoot().getBoundingClientRect().left));
                if (scriptLeft < visibleLeft - 1) {
                    const distance = (visibleLeft - scriptLeft) / workspace.scale;
                    // Moving the workspace contents to make room for the toolbox is layout, not a draft edit.
                    B.Events.disable();
                    try { roots.forEach(block => block.moveBy(distance,0)); }
                    finally { B.Events.enable(); }
                }
            });
            input.ruleSync = sync;
            input.ruleIsDragging = () => workspace?.isDragging() ?? false;
            const editingEvents = new Set([B.Events.BLOCK_CHANGE, B.Events.BLOCK_CREATE,
                B.Events.BLOCK_DELETE, B.Events.BLOCK_MOVE]);
            workspace.addChangeListener(event => {
                if (event.type === B.Events.TOOLBOX_ITEM_SELECT) revealScript();
                if (!readOnly && editingEvents.has(event.type)) {
                    sync();
                    input.dispatchEvent(new Event('stemcraft:script-edit', {bubbles:true}));
                }
            });
            sync();

            resize = new ResizeObserver(() => {
                if (!host.isConnected) return;
                B.svgResize(workspace);
                revealScript();
            });
            resize.observe(host);
            B.svgResize(workspace);
            revealScript();
            expand.onclick = () => {
                if (studio.classList.contains('blockly-stem-expanded')) { closeFull(); return; }
                studio.classList.add('blockly-stem-expanded');
                document.body.classList.add('blockly-stem-full-page');
                expand.setAttribute('aria-pressed','true');
                expand.textContent = 'Exit fullscreen';
                B.svgResize(workspace);
            };
            studio.addEventListener('keydown',event => {
                if (event.key === 'Escape' && studio.classList.contains('blockly-stem-expanded') &&
                    !B.WidgetDiv.isVisible?.() && !B.DropDownDiv.isVisible?.()) {
                    closeFull(); expand.focus();
                }
            });
        } catch (error) {
            showError('The Blockly workspace could not open. ' + error.message);
            dispose();
            mounts.delete(root);
        }
    }

    return {render,bind};
};
