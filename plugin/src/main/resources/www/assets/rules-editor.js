// Blockly owns interaction and rendering. Draft workspace metadata never runs as a rule.
window.STEMCraftRulesEditor = ({esc, iconSvg, updateMessage, nextId}) => {
    const mounts = new Map();
    let observer, scratchTheme;
    const workspaceNoteLimit = 12;
    const notesRoots = new Set(['active-for','item-events','attached-events','scope-events']);
    // An older Citizens companion cannot validate notes on its workspace root.
    const supportsNotes = opts => notesRoots.has(opts['root-type']) || opts['workspace-notes'] === 'true';
    const noteSupport = new WeakMap();
    const noteRegistries = new WeakSet();
    const filterWorkspaceNoteMenu = (B,workspace,enabled) => {
        noteSupport.set(workspace,enabled);
        const registry = B.ContextMenuRegistry?.registry;
        const action = registry?.getItem('commentCreate');
        if (!action || noteRegistries.has(registry)) return;
        const original = action.preconditionFn;
        action.preconditionFn = scope => {
            if (noteSupport.has(scope.workspace) && !noteSupport.get(scope.workspace)) return 'hidden';
            if (noteSupport.get(scope.workspace) && scope.workspace.getTopComments().length >= workspaceNoteLimit)
                return 'disabled';
            return original(scope);
        };
        noteRegistries.add(registry);
    };
    const menuWorkspaces = new WeakSet();
    const menuRegistries = new WeakSet();
    const simplifyBlockMenu = (B,workspace) => {
        menuWorkspaces.add(workspace);
        const registry = B.ContextMenuRegistry?.registry;
        if (!registry || menuRegistries.has(registry)) return;
        for (const id of ['blockInline','blockCollapseExpand']) {
            const action = registry.getItem(id);
            if (!action) continue;
            const original = action.preconditionFn;
            action.preconditionFn = scope => {
                const block = scope.block;
                if (menuWorkspaces.has(block?.workspace) &&
                    (id === 'blockInline' || !block.isCollapsed() &&
                        !['DO','ELSE'].some(socket => block.getInputTargetBlock(socket)))) return 'hidden';
                return original(scope);
            };
        }
        menuRegistries.add(registry);
    };
    const saveWorkspaceNotes = (B, workspace) => workspace.getTopComments().map(note => {
        const {x,y,width,height,text = '',collapsed = false} = B.serialization.workspaceComments.save(note,
            {addCoordinates:true,saveIds:false});
        return {x,y,width,height,text,collapsed};
    });
    const rendererName = 'stemcraft_zelos';
    const registerRenderer = B => {
        if (B.registry.hasItem(B.registry.Type.RENDERER,rendererName)) return;
        class ValueShapes extends B.zelos.ConstantProvider {
            shapeFor(connection) {
                const types = connection.getCheck();
                // Zelos defaults to a diamond if Boolean is anywhere in the list.
                // Keep diamonds for true/false-only sockets and chips.
                if (types?.length > 1 && types.includes('Boolean')) return this.ROUNDED;
                return super.shapeFor(connection);
            }
        }
        class StemcraftRenderer extends B.zelos.Renderer {
            makeConstants_() { return new ValueShapes(); }
        }
        B.blockRendering.register(rendererName,StemcraftRenderer);
    };
    const palette = {
        event:['#ffbf00','#e6ac00','#cc9900'], procedure:['#ff6680','#ff4d6a','#e6425c'], variable:['#ff8c1a','#e1790d','#bd5c04'], control:['#ffab19','#ec9c12','#cf8b17'], list:['#d55489','#b84977','#9b365e'],
        target:['#5cb1d6','#47a3ca','#2e8eb8'], condition:['#59c059','#46b946','#389438'],
        action:['#4c97ff','#4280d7','#3373cc'], reporter:['#5cb1d6','#47a3ca','#2e8eb8'],
        text:['#a644b8','#9436a5','#792987'], math:['#439b35','#37872c','#286a20'], inventory:['#d87924','#bf661c','#9e5014'],
        items:['#d87924','#bf661c','#9e5014'], drops:['#a46628','#8b5522','#6f441c'], blocks:['#748aa6','#5f748e','#4b5f77'],
        mobs:['#bc5079','#a14064','#863350'], npcs:['#197f85','#13696f','#0e555a'],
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

    const toolbarButton = (action,label,icon,attributes='') =>
        '<button type="button" class="button small icon-button" data-rule-'+action+
        ' aria-label="'+label+'" title="'+label+'" '+attributes+'>'+iconSvg(icon)+'</button>';

    function render(field, value, common, disabled) {
        const program = Array.isArray(value) ? JSON.stringify(value) : value;
        const options = Object.fromEntries(['catalogue','effect-choices','vanilla-mob-choices','custom-mob-choices','tool-choices','block-choices','max-blocks','max-depth','root-type','root-context','root-default','reporters','instructions','item-use-editor','extension-only','workspace-context','workspace-notes','workspace-layout']
            .map(key => [key,field.attributes?.['$'+key] || '']));
        return '<div class="webview-field wide stemcraft-rules" data-rule-list data-rule-options="' +
            esc(JSON.stringify(options)) + '"' + (disabled ? ' data-read-only' : '') + '>' +
            '<input type="hidden"' + common + ' value="' + esc(program || '[]') + '"' + disabled + '>' +
            '<section class="blockly-studio"><div class="blockly-stem-toolbar"><span class="blockly-stem-controls">' +
            (disabled ? '' : toolbarButton('undo','Undo','undo','disabled') +
            (supportsNotes(options) ? toolbarButton('add-note','Add note','add-note') : '')) +
            '<a class="button small icon-button" href="/editor/block-reference" target="_blank" rel="noopener" ' +
            'aria-label="Block reference (opens in a new tab)" title="Block reference">'+iconSvg('help')+'</a>' +
            toolbarButton('expand','Fullscreen','expand-corners','aria-pressed="false"')+'</span></div>' +
            '<div class="blockly-stem-canvas"><div class="blockly-stem-mount" aria-label="Rules workspace"></div>' +
            (disabled ? '' : '<div class="stem-palette-search" data-rule-search hidden><input type="search" ' +
                'placeholder="Search blocks" aria-label="Search blocks" autocomplete="off" spellcheck="false">' +
                '<span class="stem-palette-search-status" aria-live="polite"></span></div>') +
            '</div><p class="blockly-stem-status" data-rule-status role="status" aria-live="polite" hidden></p></section></div>';
    }

    // Keep one Blockly flyout. Category selection jumps to the corresponding
    // heading without disposing the blocks, so the palette can also be scrolled.
    const continuousToolbox = 'stemcraft_continuous_toolbox';
    const overlayMetrics = 'stemcraft_overlay_metrics';
    const searchableFlyout = 'stemcraft_searchable_flyout';
    const searchHeaderHeight = 44;
    const blockHelp = {
        'item-use':'Runs when a player uses this custom item, such as right-clicking with it in hand.',
        'item-while-held':'Runs while the player holds this item. Put a cooldown around actions that should not repeat every tick.',
        'item-while-carried':'Runs while the item is in the player’s inventory, even if it is not in their hand.',
        'when-started':'Runs once when a player eats or drinks the item. Drag a copy of the player chip into a block to use it.',
        'wait':'Pauses this stack, not Minecraft. Choose seconds or ticks, up to 60 seconds.',
        'while-active':'Repeats while the item’s scripts are active. The number sets the wait between runs.',
        'on-walk':'Runs when a player moves. Compare their old and new block locations if turning or moving within one block should not count.',
        'on-explosion':'Runs when an explosion happens. The blocks and drops chips are lists.',
        'repeat-times':'Runs the blocks inside for a whole number from 1 to 12. Type a count or connect a Number block. A count outside the range skips the loop.',
        'if-expression':'Runs the first stack when the check is true. The else stack runs when it is false.',
        'for-each-world':'Runs the blocks inside once for each entry in the list. An empty list does nothing.',
        'get-variable':'Reads the value last saved in this variable. Set it before using it.',
        'variable-is-unset':'Checks if this variable has no value. Empty text, zero and false are still values.',
        'unset-variable':'Removes the value from this variable. You can still set it again.',
        'type-of-variable':'Reports what kind of value the variable holds, such as a number, location or mob.',
        'has-item':'Checks whether the player has this item in their inventory.',
        'item-count':'Counts how many of this item the player has in their inventory.',
        'held-item-main':'Gets what the player is holding in their main hand.',
        'held-item-off':'Gets what the player is holding in their offhand, such as a shield.',
        'block-at-location':'Gets the block at a location, including air. It does not load new chunks.',
        'location-of':'Gets the X, Y and Z location of a player, placed block, mob, NPC or item in the world. A plain item ID has no location.',
        'safe-standing-spot':'Finds the nearest spot at the same height with a solid floor, room to stand, and no hazards like water or lava. Look up to 6 blocks away. Connect a location with a world, like a player’s location. Gives no location if there isn’t a safe spot.',
        'offset-position':'Makes a new location by moving X, Y and Z blocks from the starting location.',
        'leave-flame':'Leaves a flame for 1–5 seconds. It can set nearby creatures on fire but cannot spread to blocks or burn the player who made it.',
        'place-workshop-block':'Places a Minecraft block up to 8 blocks away, replacing the block already there. Protected areas, containers and unbreakable blocks are left alone.',
        'flash-lamp':'Makes an unlit redstone lamp look lit for a second to nearby players. It does not change the block or power redstone.',
        'hide-floor-tile':'Temporarily removes a wool block and then restores it. Only works at locations set up by the server admin.',
        'switch-stage-lamp-on':'Lights a redstone lamp. Only works at lamp locations set up by the server admin.',
        'switch-stage-lamp-off':'Turns off a redstone lamp. Only works at lamp locations set up by the server admin.',
        'plant-flower':'Plants a small flower named by the text input. The spot must support the flower and allow building.',
        'plant-workshop-plot':'Lets a scripted mob plant a flower on grass. Only works at locations set up by the server admin.',
        'reporter-entry-block':'Gets the current block from a loop over a list of blocks. It does not look up a location.',
        'can-player-stand':'Checks that a player can stand at this exact location, with safe footing and enough room. False for lava, water, unloaded chunks or a location without a world.',
        'location-is-solid':'Checks whether this loaded location contains a solid Minecraft block, such as stone. False for air and unloaded locations.',
        'drop-location-clear':'Checks whether the location is air in a loaded chunk and inside the world border.',
        'move-player-toward':'Moves only the player from this event toward a spot on the same level, up to 6 blocks away. Stops at walls, ledges or when the player crouches.',
        'drop-item-at':'Drops the requested number of items at this location. The location must be air in a loaded chunk inside the world border.',
        'colour-sheep':'Changes the wool colour of a sheep spawned by a script. Connect a name like white or light blue.',
        'navigate-mob':'Asks the mob to walk toward a location. It may stop if it cannot find a path.',
        'tag-mob':'Gives a mob one hidden tag, such as wave-one. Use tag of to read it later. This replaces its previous tag and does not change its name in Minecraft.',
        'scale-mob':'Set a mob’s size from 0.5 (half size) to 2 (double size). Type a number or connect a Number block. Works on mobs spawned by your script. A mob won’t grow into solid blocks.',
        'size-slime':'Choose a slime or magma cube size from 1 to 4. This changes its Minecraft size, not just its appearance.',
        'glow-mob':'Add the Minecraft glowing outline so players can see this mob through blocks.',
        'stop-glowing-mob':'Remove the glowing outline from this mob.',
        'baby-mob':'Make the connected mob a baby if that mob has a baby form. The same mob chip still points to it.',
        'adult-mob':'Make the connected mob an adult if that mob can grow up.',
        'mount-entity':'Put the first mob or player on the second entity as a rider.',
        'dismount-entity':'Take the rider off the connected mount.',
        'burn-in-sunlight':'Allow this zombie to burn in direct sunlight again.',
        'no-sunlight-burning':'Stop this zombie from burning in sunlight.',
        'calm-mob':'Clear this mob’s target and pause its AI so it no longer chases or wanders.',
        'wake-mob':'Turn this mob’s AI back on after calming it.',
        'mob-exists':'True if this mob is still in the world and alive. False if it died, despawned or failed to spawn.',
        'mobs-in-range':'Makes a list of mobs within the given number of blocks from a location.',
        'npc-name':'Gets the name shown for this NPC.',
        'world-list':'Lists the worlds currently loaded on the server.',
        'world-named':'Finds a world that is already loaded. Type its name or connect a Text block.',
        'world-of-player':'Gets the world that the player is currently in.',
        'stopwatch-seconds':'Reports seconds since the stopwatch started. Subtract two readings to measure elapsed time.',
        'number':'A number you can type and use in maths, timers, or coordinates.',
        'text':'Text you can type and connect to a block that needs a name or message.',
        'arithmetic-add':'Add the two numbers together.',
        'arithmetic-subtract':'Take the second number away from the first.',
        'arithmetic-multiply':'Multiply the first number by the second.',
        'arithmetic-divide':'Divide the first number by the second. You can’t divide by zero.',
        'arithmetic-remainder':'Find the remainder after dividing the first number by the second.',
        'round-nearest':'Round to the nearest whole number.',
        'round-up':'Round up to the next whole number.',
        'round-down':'Round down to the next whole number.',
        'coordinate-x':'Read the east–west coordinate of a location.',
        'coordinate-y':'Read the height of a location.',
        'coordinate-z':'Read the north–south coordinate of a location.',
        'world-name':'Read the name of the connected world.',
        'world-dimension':'Read the dimension, such as the Overworld, Nether or End.',
        'world-weather':'Read whether it’s clear, raining or thundering in the connected world.',
        'biome-at-player':'Read the Minecraft biome where the player is standing.',
        'slime-size':'Get the size of a slime or magma cube.',
        'entry-mob':'Use the current mob inside a loop over a list of mobs.',
        'boolean-value':'Choose true or false to use in a check.',
        'get-variable':'Read the value stored in this variable.',
        'variable-is-unset':'True if this variable has no value. Zero, false and empty text are still values.',
        'not':'Flips a check: true becomes false, and false becomes true.',
        'and':'True only if both checks are true.',
        'or':'True if at least one of the checks is true.'
    };
    const searchText = text => text.toLowerCase().replace(/[_-]/g,' ').trim();
    function registerContinuousToolbox(B) {
        if (B.registry.hasItem(B.registry.Type.TOOLBOX, continuousToolbox)) return;
        // Only the category rail consumes canvas width. The flyout and its pinned
        // search header sit over the canvas; Blockly must not pan scripts to fit them.
        B.registry.register(B.registry.Type.METRICS_MANAGER, overlayMetrics, class extends B.MetricsManager {
            getFlyoutMetrics(own) {
                return {...super.getFlyoutMetrics(own),width:0,height:0};
            }
        });
        B.registry.register(B.registry.Type.FLYOUTS_VERTICAL_TOOLBOX, searchableFlyout, class extends B.VerticalFlyout {
            getWidth() { return Math.max(200,super.getWidth()); }
            hide() {
                super.hide();
                this.targetWorkspace?.getToolbox()?.syncSearch?.(false);
            }
            position() {
                if (!this.isVisible() || !this.targetWorkspace.isVisible()) return;
                const width = this.getWidth();
                this.height_ = Math.max(this.CORNER_RADIUS * 2,
                    this.targetWorkspace.getMetricsManager().getViewMetrics().height - searchHeaderHeight);
                this.setBackgroundPath(width - this.CORNER_RADIUS,this.height_ - this.CORNER_RADIUS * 2);
                this.positionAt_(width,this.height_,this.getX(),searchHeaderHeight);
            }
        });
        B.registry.register(B.registry.Type.TOOLBOX, continuousToolbox, class extends B.Toolbox {
            handleToolboxItemResize() {
                const workspace = this.getWorkspace();
                const offset = workspace.getMetricsManager().getAbsoluteMetrics();
                workspace.translate(workspace.scrollX + offset.left,workspace.scrollY + offset.top);
                B.svgResize(workspace);
            }
            setSelectedItem(item) {
                super.setSelectedItem(item && item === this.getSelectedItem() ? null : item);
            }
            onTreeBlur() {
                // Blockly's focus tree does not know about the HTML search field.
                // Do not dismiss the overlay when focus moves to that field.
            }
            updateFlyout_(previous, selected) {
                const flyout = this.getFlyout();
                if (!flyout) return;
                if (this.searchField?.value) this.searchField.value = '';
                if (!selected) {
                    flyout.hide();
                    this.syncSearch?.(false);
                    return;
                }
                if (!flyout.isVisible() || this.searching) this.showCategories();
                const title = flyout.getContents().map(item => item.getElement())
                    .find(element => element.getButtonText?.() === selected.getName());
                const palette = flyout.getWorkspace();
                if (title) palette.scrollbar?.setY(Math.max(0,
                    title.getPosition().y * palette.scale - palette.getMetricsManager().getScrollMetrics().top - 8));
                this.syncSearch?.(true);
            }
            searchKey(type,variable) {
                return type + (variable ? ':'+variable : '');
            }
            showCategories() {
                const flyout = this.getFlyout();
                flyout.show(this.getToolboxItems().flatMap(category => [
                    {kind:'label', text:category.getName(), 'web-class':'stem-palette-heading', gap:12},
                    ...category.getContents()
                ]));
                this.searching = false;
                this.searchLabels = new Map(flyout.getContents().map(item => item.getElement())
                    .filter(element => typeof element.type === 'string')
                    .map(block => [this.searchKey(block.type,block.getFieldValue('VARIABLE')),searchText(block.toString(240) + ' ' + (block.getTooltip?.() || ''))]));
                if (this.searchStatus) this.searchStatus.textContent = '';
            }
            searchBlocks(value) {
                const terms = searchText(value).split(/\s+/).filter(Boolean);
                const flyout = this.getFlyout();
                if (!flyout?.isVisible()) return;
                if (!terms.length) {
                    this.updateFlyout_(this.getSelectedItem(),this.getSelectedItem());
                    return;
                }
                const results = this.getToolboxItems().flatMap(category => category.getContents()
                    .filter(block => {
                        if (block.kind !== 'block') return false;
                        const text = searchText(category.getName()) + ' ' + (this.searchLabels.get(this.searchKey(block.type,block.fields?.VARIABLE)) || '');
                        return terms.every(term => text.includes(term));
                    }));
                flyout.show(results.length ? results :
                    [{kind:'label',text:'No matching blocks', 'web-class':'stem-palette-heading'}]);
                const palette = flyout.getWorkspace();
                palette.scrollbar?.setY(0);
                this.searching = true;
                this.searchStatus.textContent = results.length === 1 ? '1 matching block' : results.length + ' matching blocks';
                this.syncSearch?.(true);
            }
            refreshSelection() {
                const selected = this.getSelectedItem();
                if (selected) this.updateFlyout_(selected, selected);
            }
            refreshCategoryContents(category, contents, selectCategory=true) {
                category.updateFlyoutContents(contents);
                this.getFlyout()?.hide();
                if (selectCategory && category !== this.getSelectedItem()) this.setSelectedItem(category);
                else this.refreshSelection();
            }
        });
    }

    function bind(root, localDraft = null, collectReference = null) {
        const B = window.Blockly;
        const input = root.querySelector('input[type=hidden]');
        const studio = root.querySelector('.blockly-studio');
        const host = root.querySelector('.blockly-stem-mount');
        const status = root.querySelector('[data-rule-status]');
        const expand = root.querySelector('[data-rule-expand]');
        const undo = root.querySelector('[data-rule-undo]');
        const addNote = root.querySelector('[data-rule-add-note]');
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
        const setFullscreenButton = expanded => {
            const label = expanded ? 'Exit fullscreen' : 'Fullscreen';
            expand.setAttribute('aria-pressed',String(expanded));
            expand.setAttribute('aria-label',label);
            expand.title = label;
            expand.innerHTML = iconSvg(expanded ? 'shrink-corners' : 'expand-corners');
        };
        const closeFull = () => {
            studio.classList.remove('blockly-stem-expanded');
            document.body.classList.remove('blockly-stem-full-page');
            setFullscreenButton(false);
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
            const itemUseEditor = opts['item-use-editor'] === 'true';
            const extensionOnly = opts['extension-only'] === 'true';
            const editingContext = JSON.parse(opts['workspace-context'] || '{}');
            const proceduresEnabled = editingContext.proceduresEnabled === true;
            if (editingContext.targetKind) host.dataset.scriptTarget = editingContext.targetKind;
            const specs = JSON.parse(opts.catalogue || '[]');
            const blockChoices = JSON.parse(opts['block-choices'] || '{}');
            const rootType = opts['root-type'];
            const notesEnabled = supportsNotes(opts) && !!B.serialization.workspaceComments;
            const layoutEnabled = notesRoots.has(opts['root-type']) || opts['workspace-layout'] === 'true';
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
            const exactBlockIds = new Map();
            const registeredDraftTypes = new Map();
            const name = id => {
                // Preserve the exact namespaced ID (including underscores) for save.
                const encoded = id.includes(':')
                    ? 'ext_' + Array.from(id,c=>c.charCodeAt(0).toString(16)).join('_')
                    : id.replace(/-/g,'_');
                const type = prefix + encoded;
                exactBlockIds.set(type,id);
                return type;
            };
            // The toolbox owns the category assignment. Apply that same style to every
            // instance (including shadows), not a separately chosen colour per block.
            const categoryByType = new Map();
            const make = (id, init) => {
                const type = name(id);
                blockNames.push(type);
                registeredDraftTypes.set(id,type);
                B.Blocks[type] = {init() {
                    init.call(this);
                    const category = categoryByType.get(type);
                    if (category) this.setStyle(styleName(category));
                    if (blockHelp[id] && (id !== 'get-variable' || !this.getTooltip())) this.setTooltip(blockHelp[id]);
                    if (!this.getTooltip()) {
                        const spec=byId.get(id);
                        const label=spec?.label || reporters.get(id.replace(/^reporter-/,''))?.label;
                        const result=this.outputConnection?.getCheck() || [];
                        const help = spec?.help || (spec && hat(spec)
                            ? 'Starts the blocks underneath when this event happens.'
                            : spec?.children ? 'Controls when the blocks inside run: ' + label + '.'
                            : label ? 'Use this block to ' + label.charAt(0).toLowerCase() + label.slice(1) + '.'
                            : result.includes('Boolean') ? 'Use the true or false result in an if block.'
                            : result.includes('StemcraftNumber') ? 'Connect this result to a slot that takes a number.'
                            : result.includes('StemcraftText') ? 'Connect this result to a slot that takes text.'
                            : 'Connect this block to another block to use it in your script.');
                        this.setTooltip(help);
                    }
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
                ? new B.FieldNumber(option.initial,option.min,option.max,option.precision ?? 1)
                : textField(option.initial,option.kind === 'block' || option.kind === 'tool' ? examples(option.kind) : null);
            const hat = spec => spec.contexts.includes(rootContext);
            const registered = specs.filter(spec => spec.id !== rootType);

            const recovering = !readOnly && Array.isArray(localDraft?.blocks) && localDraft.blocks.length <= 320;
            const variablesEnabled = byId.has('set-variable');
            const validVariable = value => typeof value === 'string' && /^[a-z][a-z0-9_-]{0,23}$/.test(value);
            const variableNames = new Set();
            const variableName = raw => {
                const value = String(raw ?? '').trim().toLowerCase();
                if (!validVariable(value)) throw new Error(
                    'Start with a letter. Use up to 24 letters, numbers, dashes or underscores.');
                return value;
            };
            const loadNames = value => {
                if (Array.isArray(value)) { value.forEach(loadNames); return; }
                if (!value || typeof value !== 'object') return;
                const variableKinds = ['variable','variable-type','variable-truth','location-variable'];
                const found = ['set-variable','unset-variable'].includes(value.type) ? value['variable-name']
                    : ['give-player-items','exchange-player-items','take-open-container-items'].includes(value.type) ? value.result
                    : variableKinds.includes(value.kind) || value.reporter === 'variable' || ['variable-truth','variable-is-unset'].includes(value.op) ? value.name
                    : ['variable','variable-type'].includes(value.property) ? value.kind : null;
                if (typeof found === 'string') variableNames.add(variableName(found));
                Object.values(value).forEach(loadNames);
            };
            if (variablesEnabled) {
                if (recovering && Array.isArray(localDraft.variables)) {
                    localDraft.variables.filter(validVariable).forEach(id=>variableNames.add(id));
                } else {
                    loadNames(saved);
                    const declared = lifetime['editor-layout']?.variables;
                    if (Array.isArray(declared)) declared.filter(validVariable).forEach(id=>variableNames.add(id));
                }
            }
            const sortedVariables = () => [...variableNames].sort();
            const variableField = () => {
                const selector = new B.FieldDropdown(() => variableNames.size
                    ? sortedVariables().map(value => [value,value]) : [['make a variable first','']]);
                const validate = selector.doClassValidation_?.bind(selector);
                if (validate) selector.doClassValidation_ = value => {
                    if (validVariable(value)) variableNames.add(value);
                    selector.getOptions(false);
                    return validate(value);
                };
                const load = selector.loadState?.bind(selector);
                if (load) selector.loadState = value => {
                    if (validVariable(value)) variableNames.add(value);
                    load(value);
                };
                return selector;
            };
            const variableFrom = block => variableName(block.getFieldValue('VARIABLE'));
            const variableConnection = (id,value) => ({block:{type:name(id),fields:{VARIABLE:value}}});
            const variableReferences = (workspace,value) => workspace.getAllBlocks(false)
                .filter(block => block.getField('VARIABLE') && block.getFieldValue('VARIABLE') === value);
            const refreshVariablePalette = (select=true) => {
                const toolbox = workspace.getToolbox();
                const category = toolbox?.getToolboxItems().find(item => item.getName() === 'Variables');
                if (category) toolbox.refreshCategoryContents(category,variablePalette(),select);
            };
            const variableAction = callback => {
                try { callback(); }
                catch (error) { window.alert(error.message); }
            };
            const groupVariableChange = callback => {
                const previousGroup = B.Events.getGroup();
                B.Events.setGroup(true);
                try { callback(); }
                finally { B.Events.setGroup(previousGroup); }
            };
            const variableDialog = previous => {
                if (root.querySelector('.stem-variable-dialog')) return;
                const dialog = document.createElement('dialog');
                dialog.className = 'editor-dialog stem-variable-dialog';
                dialog.setAttribute('aria-labelledby',prefix+'variable-title');
                dialog.innerHTML = `<header class="dialog-head stem-variable-heading">
                    <span class="stem-variable-symbol" aria-hidden="true">${previous ? '✎' : '+'}</span>
                    <h2 id="${prefix}variable-title">${previous ? 'Rename variable' : 'Make a variable'}</h2>
                </header>
                <div class="stem-variable-body">
                    <label for="${prefix}variable-name">Variable name</label>
                    <input id="${prefix}variable-name" type="text" maxlength="24" autocomplete="off" autocapitalize="none"
                        spellcheck="false" placeholder="e.g. cloud-spot"
                        aria-describedby="${prefix}variable-hint ${prefix}variable-error">
                    <small id="${prefix}variable-hint">Start with a letter. Dashes and underscores are fine.</small>
                    <p id="${prefix}variable-error" class="stem-variable-error" role="alert" hidden></p>
                </div>
                <footer class="dialog-actions stem-variable-actions">
                    <button type="button" class="button" data-cancel>Cancel</button>
                    <button type="button" class="button primary" data-accept>${previous ? 'Rename' : 'Create variable'}</button>
                </footer>`;
                const field = dialog.querySelector('input');
                const error = dialog.querySelector('[role=alert]');
                field.value = previous || '';
                const accept = () => {
                    try {
                        const next = variableName(field.value);
                        if (next === previous) { dialog.close(); return; }
                        if (variableNames.has(next)) throw new Error('That variable already exists.');
                        if (!previous && variableNames.size >= 320) throw new Error('Create at most 320 variables.');
                        const references = variableReferences(workspace,previous || '');
                        variableNames.add(next);
                        groupVariableChange(() => references.forEach(block => block.setFieldValue(next,'VARIABLE')));
                        if (previous) variableNames.delete(previous);
                        dialog.close();
                        variableMetadataChanged();
                    } catch (problem) {
                        error.textContent = problem.message;
                        error.hidden = false;
                        field.setAttribute('aria-invalid','true');
                        field.focus();
                    }
                };
                field.addEventListener('input', () => {
                    error.hidden = true;
                    field.removeAttribute('aria-invalid');
                });
                field.addEventListener('keydown', event => {
                    if (event.key !== 'Enter' || event.isComposing) return;
                    event.preventDefault();
                    accept();
                });
                dialog.querySelector('[data-cancel]').onclick = () => dialog.close();
                dialog.querySelector('[data-accept]').onclick = accept;
                const previousFocus = document.activeElement;
                dialog.addEventListener('close', () => {
                    dialog.remove();
                    if (previousFocus?.isConnected) previousFocus.focus({preventScroll:true});
                },{once:true});
                root.append(dialog);
                dialog.showModal();
                field.focus();
                field.select();
            };
            const deleteVariable = value => {
                if (!window.confirm('Delete ' + value + ' and all blocks that use it?')) return;
                const references = variableReferences(workspace,value);
                groupVariableChange(() => {
                    references.forEach(block => { if (block.workspace) block.dispose(!block.outputConnection); });
                });
                variableNames.delete(value);
                variableMetadataChanged();
            };
            const variableMetadataChanged = () => {
                refreshVariablePalette();
                sync();
                input.dispatchEvent(new Event('stemcraft:script-edit',{bubbles:true}));
            };
            const addVariableMenu = block => {
                block.customContextMenu = options => {
                    const value = block.getFieldValue('VARIABLE');
                    if (readOnly || !variableNames.has(value)) return;
                    options.push(
                        {text:'Rename ' + value + '…',enabled:true,callback:() => variableDialog(value)},
                        {text:'Delete ' + value + '…',enabled:true,callback:() => variableAction(() => deleteVariable(value))}
                    );
                };
            };
            const defineProcedure = 'define-procedure';
            const callProcedure = 'call-procedure';
            const callResult = 'procedure-result';
            const procedureParameter = 'procedure-parameter';
            const procedureReturn = 'return-procedure';
            const functionTypes = {
                text:['Text','StemcraftText'], number:['Number','StemcraftNumber'], boolean:['Boolean','Boolean'],
                list:['List','StemcraftList'], player:['Player','StemcraftPlayer','StemcraftItemEventPlayer'],
                mob:['Mob','StemcraftEntity'], entity:['Entity','StemcraftEntity','StemcraftPlayer','StemcraftItemEventPlayer'],
                block:['Block','StemcraftBlock'], item:['Item stack','StemcraftItem'], location:['Location','StemcraftPosition'],
                world:['World','StemcraftWorld'], material:['Material','StemcraftLiteral','StemcraftText'],
                category:['Block category','StemcraftCategory']
            };
            const typedChecks = type => functionTypes[type]?.slice(1) || ['StemcraftNumber'];
            const outputsFor = type => type === 'player' ? ['StemcraftPlayer','StemcraftEntity'] : typedChecks(type);
            const partId = () => Array.from(self.crypto.getRandomValues(new Uint32Array(2)),n=>n.toString(16)).join('-');

            const definitions = () => workspace.getTopBlocks(false)
                .filter(block => block.type === name(defineProcedure));
            const procedureName = (raw, except=null) => {
                const title = String(raw ?? '').trim();
                if (!title || title.length > 32 || /[\u0000-\u001f\u007f-\u009f]/.test(title))
                    throw new Error('Enter a name of up to 32 characters.');
                if (definitions().some(block => block !== except && block.getFieldValue('TITLE').toLowerCase() === title.toLowerCase()))
                    throw new Error('A My Block already has that name.');
                return title;
            };
            const nameProcedureDialog = (definition,onAccept) => {
                if (root.querySelector('.stem-procedure-dialog')) return;
                const dialog = document.createElement('dialog');
                dialog.className = 'editor-dialog stem-procedure-dialog';
                dialog.setAttribute('aria-labelledby',prefix+'procedure-title');
                const parts = (definition?.stemParts || []).map(part=>({...part}));
                dialog.innerHTML = `<div class="stem-procedure-dialog-body">
                    <header class="dialog-head"><h2 id="${prefix}procedure-title">${definition ? 'Edit My Block' : 'Make a Block'}</h2></header>
                    <div class="stem-procedure-preview"><span></span></div>
                    <label class="stem-procedure-name">Block name<input type="text" maxlength="32" autocomplete="off" required></label>
                    <div class="stem-procedure-tools">
                        <label>Add an input <select data-type>
                            ${Object.entries(functionTypes).map(([id,[label]])=>'<option value="'+id+'">'+label+'</option>').join('')}
                        </select></label>
                        <button type="button" data-input>Add input</button>
                        <button type="button" data-label>Add label</button>
                    </div>
                    <ol class="stem-procedure-parts" aria-label="Block signature"></ol>
                    <label class="stem-procedure-result">Return value type <select data-result>
                        ${Object.entries(functionTypes).map(([id,[label]])=>'<option value="'+id+'">'+label+'</option>').join('')}
                    </select><small>Used when this block contains a Return.</small></label>
                    <p class="stem-procedure-error" role="alert" hidden></p>
                    <div class="dialog-actions">
                        <button type="button" data-cancel>Cancel</button>
                        <button type="button" class="primary" data-accept>${definition ? 'Save' : 'Make a Block'}</button>
                    </div>
                </div>`;
                const nameInput = dialog.querySelector('input');
                const error = dialog.querySelector('[role=alert]');
                const preview = dialog.querySelector('.stem-procedure-preview');
                const partsList = dialog.querySelector('.stem-procedure-parts');
                const returnType = dialog.querySelector('[data-result]');
                returnType.value = definition?.stemReturnType || 'number';
                const updatePreview = () => {
                    const signature = document.createElement('span');
                    signature.className = 'stem-signature-block';
                    signature.textContent = nameInput.value.trim() || 'block name';
                    preview.replaceChildren(signature);
                    for (const part of parts) {
                        const piece = document.createElement('span');
                        piece.className = part.kind === 'input' ? 'stem-signature-input' : 'stem-signature-label';
                        piece.textContent = part.kind === 'input' ? (part.name || functionTypes[part.type][0])
                            : (part.text || 'label');
                        signature.append(piece);
                    }
                    error.hidden = true;
                    nameInput.removeAttribute('aria-invalid');
                };
                const drawParts = (focus=-1) => {
                    partsList.replaceChildren();
                    parts.forEach((part,index)=>{
                        const row = document.createElement('li');
                        const field = document.createElement('input');
                        field.type='text'; field.maxLength=part.kind === 'input' ? 24 : 32;
                        field.value=part.kind === 'input' ? part.name : part.text;
                        const typeName=part.kind === 'input' ? functionTypes[part.type][0] : 'Label';
                        field.setAttribute('aria-label', typeName+' '+(index+1));
                        field.addEventListener('input',()=>{
                            part[part.kind === 'input' ? 'name' : 'text']=field.value;
                            updatePreview();
                        });
                        const caption = document.createElement('span');
                        caption.textContent=typeName;
                        row.append(caption,field);
                        for (const [icon,title,move] of [['↑','Move earlier',-1],['↓','Move later',1],['×','Remove',0]]) {
                            const button=document.createElement('button');
                            button.type='button'; button.textContent=icon;
                            button.setAttribute('aria-label',title+' '+typeName.toLowerCase());
                            if (move) button.disabled = index+move < 0 || index+move >= parts.length;
                            button.onclick=()=>{
                                const [changed]=parts.splice(index,1);
                                if (move) parts.splice(index+move,0,changed);
                                drawParts(move ? index+move : Math.min(index,parts.length-1));
                            };
                            row.append(button);
                        }
                        partsList.append(row);
                        if (focus===index) { field.focus(); field.select(); }
                    });
                    updatePreview();
                };
                const addPart = part => {
                    if (parts.length >= 12) { error.textContent='Use up to 12 inputs and labels.'; error.hidden=false; return; }
                    parts.push(part); drawParts(parts.length-1);
                };
                dialog.querySelector('[data-input]').onclick=()=>{
                    const type=dialog.querySelector('[data-type]').value;
                    const n=parts.filter(part=>part.kind==='input').length;
                    if (n>=8) { error.textContent='Use up to 8 inputs.'; error.hidden=false; return; }
                    addPart({kind:'input',id:partId(),name:'input'+(n+1),type});
                };
                dialog.querySelector('[data-label]').onclick=()=>addPart({kind:'label',text:'label'});
                const accept = () => {
                    try {
                        const names=new Set();
                        const checked=parts.map(part=>{
                            if (part.kind==='label') {
                                const text=part.text.trim();
                                if (!text) throw new Error('Enter text for each label, or remove it.');
                                return {kind:'label',text};
                            }
                            const title=part.name.trim();
                            if (!/^[a-zA-Z][a-zA-Z0-9_]{0,23}$/.test(title) || names.has(title.toLowerCase()))
                                throw new Error('Give each input a unique name using letters, numbers or underscores.');
                            names.add(title.toLowerCase());
                            return {...part,name:title};
                        });
                        onAccept(procedureName(nameInput.value,definition),checked,returnType.value);
                        dialog.close();
                    } catch (e) {
                        error.textContent = e.message;
                        error.hidden = false;
                        nameInput.setAttribute('aria-invalid','true');
                        nameInput.focus();
                    }
                };
                nameInput.value = definition?.getFieldValue('TITLE') || '';
                drawParts();
                nameInput.addEventListener('input',updatePreview);
                nameInput.addEventListener('keydown',event => {
                    if (event.key !== 'Enter' || event.isComposing) return;
                    event.preventDefault();
                    accept();
                });
                dialog.querySelector('[data-cancel]').onclick = () => dialog.close();
                dialog.querySelector('[data-accept]').onclick = accept;
                const previousFocus = document.activeElement;
                dialog.addEventListener('close',() => {
                    dialog.remove();
                    if (previousFocus?.isConnected) previousFocus.focus({preventScroll:true});
                },{once:true});
                root.append(dialog);
                dialog.showModal();
                nameInput.focus();
                nameInput.select();
            };
            const hasReturn = definition => definition.getDescendants(false).some(block=>block.type===name(procedureReturn));
            const definitionFor = key => definitions().find(block=>block.stemProcedure===key);
            const enclosingDefinition = block => {
                let parent=block?.getSurroundParent();
                while (parent && parent.type!==name(defineProcedure)) parent=parent.getSurroundParent();
                return parent;
            };
            const signatureState = definition => ({procedure:definition.stemProcedure,parts:definition.stemParts || [],
                returnType:definition.stemReturnType || 'number'});
            const parameterState = (definition,part) => ({procedure:definition.stemProcedure,
                parameter:part.id,valueType:part.type});
            const procedurePalette = () => [
                {kind:'button',text:'Make a Block',callbackkey:'stem-procedure-make'},
                {kind:'block',type:name(procedureReturn),inputs:{VALUE:{shadow:functionShadow('number')}}},
                ...definitions().flatMap(definition=>{
                    const fields={TITLE:definition.getFieldValue('TITLE')};
                    const extraState=signatureState(definition);
                    const blocks=[{kind:'block',type:name(callProcedure),fields,extraState}];
                    if (hasReturn(definition)) blocks.push({kind:'block',type:name(callResult),fields,extraState});
                    for (const part of extraState.parts.filter(part=>part.kind==='input'))
                        blocks.push({kind:'block',type:name(procedureParameter),fields:{TITLE:part.name},
                            extraState:parameterState(definition,part)});
                    return blocks;
                })
            ];
            const functionShadow = type => {
                switch (type) {
                    case 'number': return {type:name('number'),fields:{NUMBER:0}};
                    case 'text': return {type:name('text'),fields:{TEXT:''}};
                    case 'boolean': return {type:name('boolean-value'),fields:{FLAG:'false'}};
                    case 'material': return {type:name('literal'),fields:{TEXT:'stone'}};
                    case 'category': return {type:name('category-value'),fields:{TEXT:'#ore'}};
                    default: return null;
                }
            };
            const applySignature = (block,parts,valueType) => {
                const key=JSON.stringify([parts,valueType]);
                if (block.stemSignatureKey===key) return;
                block.stemSignatureKey=key;
                block.stemParts=parts; block.stemReturnType=valueType;
                const isDefinition=block.type===name(defineProcedure);
                const connections=new Map(), shadows=new Map();
                for (const input of block.inputList.slice()) {
                    if (!input.name.startsWith('SIG_')) continue;
                    const child=input.connection?.targetBlock();
                    if (child?.isShadow()) shadows.set(input.name,{state:B.serialization.blocks.save(child),
                        checks:child.outputConnection.getCheck() || []});
                    if (child && !child.isShadow()) {
                        input.connection.disconnect();
                        connections.set(input.name,child.outputConnection);
                    }
                    block.removeInput(input.name);
                }
                parts.forEach((part,index)=>{
                    if (part.kind==='label' || isDefinition) {
                        const value=part.kind==='label' ? part.text : new EventChip(null,part.name,{
                            pick:(x,y)=>eventSocket(null,x,y,outputsFor(part.type),candidate=>enclosingDefinition(candidate)===block),
                            place:(x,y,target)=>copyProcedureParameter(block,part,x,y,target)
                        });
                        block.appendDummyInput('SIG_'+index).appendField(value);
                    } else {
                        const input=block.appendValueInput('SIG_'+part.id).setCheck(typedChecks(part.type)).appendField(part.name);
                        const previous=connections.get(input.name);
                        if (previous && input.connection.getConnectionChecker().doTypeChecks(input.connection,previous))
                            input.connection.connect(previous);
                        else {
                            const shadow=shadows.get(input.name);
                            const state=shadow && typedChecks(part.type).some(check=>shadow.checks.includes(check))
                                ? shadow.state : functionShadow(part.type);
                            if (state) input.connection.setShadowState(state);
                        }
                    }
                });
                if (isDefinition) block.moveInputBefore('DO',null);
                if (block.type===name(callResult)) block.outputConnection.setCheck(outputsFor(valueType));
                block.setInputsInline(true);
            };
            let previousProcedurePalette = '';
            const refreshProcedures = () => {
                const category = workspace.getToolbox()?.getToolboxItems().find(item => item.getName() === 'My Blocks');
                if (!category) return;
                const defs = new Map(definitions().map(block => [block.stemProcedure,block]));
                const fingerprint = JSON.stringify([...defs.values()].map(definition=>[
                    definition.getFieldValue('TITLE'), signatureState(definition), hasReturn(definition)]));
                if (fingerprint === previousProcedurePalette) return;
                previousProcedurePalette = fingerprint;
                for (const block of workspace.getAllBlocks(false)) {
                    if ([name(callProcedure),name(callResult)].includes(block.type)) {
                        const definition = defs.get(block.stemProcedure);
                        const title = definition?.getFieldValue('TITLE') || 'Missing My Block';
                        if (block.getFieldValue('TITLE') !== title) block.setFieldValue(title,'TITLE');
                        if (definition) applySignature(block,definition.stemParts || [],definition.stemReturnType || 'number');
                    } else if (block.type===name(procedureParameter)) {
                        const part=defs.get(block.stemProcedure)?.stemParts?.find(p=>p.id===block.stemParameter);
                        const title=part?.name || 'Missing input';
                        if (block.getFieldValue('TITLE')!==title) block.setFieldValue(title,'TITLE');
                        if (part) { block.stemValueType=part.type; block.outputConnection.setCheck(outputsFor(part.type)); }
                    } else if (block.type===name(procedureReturn)) {
                        const owner=enclosingDefinition(block);
                        if (owner) block.getInput('VALUE').connection.setCheck(typedChecks(owner.stemReturnType || 'number'));
                    }
                }
                workspace.getToolbox().refreshCategoryContents(category,procedurePalette(),false);
            };
            if (proceduresEnabled) {
                for (const type of [defineProcedure,callProcedure,callResult]) make(type,function() {
                    const isDefinition = type === defineProcedure;
                    this.setStyle(styleName('procedure'));
                    const header = this.appendDummyInput('HEADER');
                    if (isDefinition) {
                        this.hat = 'cap';
                        header.appendField('define');
                    }
                    header.appendField(new B.FieldLabelSerializable('My Block'),'TITLE');
                    if (isDefinition) {
                        this.appendStatementInput('DO').setCheck('StemcraftStatement');
                        this.setTooltip('Put the steps for this reusable block here. They run only when you call it.');
                        if (!readOnly) this.customContextMenu = options => {
                            options.push({text:'Edit My Block…',enabled:true,
                                callback:() => nameProcedureDialog(this,(title,parts,valueType) => {
                                    this.setFieldValue(title,'TITLE');
                                    applySignature(this,parts,valueType);
                                    refreshProcedures(); sync();
                                    input.dispatchEvent(new Event('stemcraft:script-edit',{bubbles:true}));
                                })});
                        };
                    } else if (type===callResult) {
                        this.setOutput(true,'StemcraftNumber');
                        this.setTooltip('Runs this My Block and plugs its returned value into another block.');
                    } else {
                        this.setPreviousStatement(true,'StemcraftStatement');
                        this.setNextStatement(true,'StemcraftStatement');
                        this.setTooltip('Runs the steps from this My Block’s definition.');
                    }
                    this.saveExtraState = () => signatureState(this);
                    this.loadExtraState = state => {
                        this.stemProcedure = state.procedure;
                        applySignature(this,state.parts || [],state.returnType || 'number');
                    };
                });
                make(procedureParameter,function() {
                    this.appendDummyInput().appendField(new B.FieldLabelSerializable('input'),'TITLE');
                    this.setOutput(true,'StemcraftNumber'); this.setStyle(styleName('procedure'));
                    this.setTooltip('Reads the matching input from this call, only inside its definition.');
                    this.saveExtraState=()=>({procedure:this.stemProcedure,parameter:this.stemParameter,valueType:this.stemValueType});
                    this.loadExtraState=state=>{
                        this.stemProcedure=state.procedure; this.stemParameter=state.parameter; this.stemValueType=state.valueType;
                        this.outputConnection.setCheck(outputsFor(state.valueType));
                    };
                });
                make(procedureReturn,function() {
                    this.appendValueInput('VALUE').appendField('return').setCheck('StemcraftNumber');
                    this.setPreviousStatement(true,'StemcraftStatement');
                    this.setStyle(styleName('procedure'));
                    this.setTooltip('Stop this call and pass a value back. The value-shaped call appears in My Blocks.');
                    this.saveExtraState=()=>({valueType:enclosingDefinition(this)?.stemReturnType || this.stemValueType || 'number'});
                    this.loadExtraState=state=>{
                        this.stemValueType=state.valueType;
                        this.getInput('VALUE').connection.setCheck(typedChecks(state.valueType));
                    };
                });
            }
            const registerVariableButton = () =>
                workspace.registerButtonCallback('stem-variable-make', () => variableDialog(null));

            const chipOrder = ['player','npc','mob','target','location','spawned-mob','block','tool','items','blocks','from','to','damage','applied-damage','damager','cause','reply'];
            const isSpawn = id => id === 'spawn-mob' || id === 'spawn-custom-mob';
            const getEventLists = spec => Object.entries(isSpawn(spec?.id) ? {'spawned-mob':'Spawned mob'} : spec?.['event-values'] || {})
                .map(([key,label]) => [key, String(label).toLowerCase()])
                .sort(([a],[b]) => chipOrder.indexOf(a)-chipOrder.indexOf(b) || a.localeCompare(b));
            const workspacePoint = (block, connection) => {
                const position = block.getRelativeToSurfaceXY();
                const offset = connection.getOffsetInBlock();
                return new DOMPoint(position.x + offset.x, position.y + offset.y)
                    .matrixTransform(workspace.getCanvas().getScreenCTM());
            };
            const eventType = key => ({
                block:'StemcraftReporter', tool:'StemcraftReporter', blocks:'StemcraftList', items:'StemcraftList', from:'StemcraftPosition', to:'StemcraftPosition',
                damage:'StemcraftNumber', 'applied-damage':'StemcraftNumber', cause:'StemcraftText', reply:'StemcraftText', damager:'StemcraftEntity', player:'StemcraftItemEventPlayer', npc:'StemcraftNpc', mob:'StemcraftEntity', target:'StemcraftEntity', location:'StemcraftPosition', 'spawned-mob':'StemcraftEntity'
            })[key];
            const eventOutputs = key => [eventType(key),...({block:['StemcraftBlock'],tool:['StemcraftItem'],player:['StemcraftPlayer']}[key] || [])];
            const eventBlockId = key => (eventType(key)==='StemcraftList' ? 'event-list-' : 'event-value-') + key;
            const withItemPlayer = input => {
                input.setCheck('StemcraftItemEventPlayer');
                // The native item program already targets event.player. Expose that default
                // as a replaceable chip in Blockly without changing the persisted script.
                input.connection.setShadowState({type:name(eventBlockId('player'))});
                return input;
            };
            const eventSocket = (key,x,y,outputs=eventOutputs(key),accept=()=>true) => workspace.getAllBlocks(false).reduce((best,block) => {
                if (!block.getSvgRoot() || !accept(block)) return best;
                for (const input of block.inputList) {
                    const connection=input.connection;
                    if (!connection?.getCheck()?.some(type => outputs.includes(type)) ||
                        (connection.isConnected() && !connection.targetBlock()?.isShadow())) continue;
                    const point=workspacePoint(block,connection);
                    const distance=Math.hypot(x-point.x,y-point.y);
                    if (distance < (best?.distance ?? 62)) best={block,connection,distance};
                }
                return best;
            },null);
            const copyEventValue = (key,x,y,target,result) => {
                const pos = new DOMPoint(x,y).matrixTransform(workspace.getCanvas().getScreenCTM().inverse());
                B.Events.setGroup(true);
                try {
                    const block = B.serialization.blocks.append({type:name(eventBlockId(key)),x:pos.x,y:pos.y,...(result ? {extraState:{result}} : {})},workspace);
                    if (target && (!target.connection.isConnected() || target.connection.targetBlock()?.isShadow())) target.connection.connect(block.outputConnection);
                    block.select();
                } finally { B.Events.setGroup(false); }
            };
            const copyProcedureParameter = (definition,part,x,y,target) => {
                const pos = new DOMPoint(x,y).matrixTransform(workspace.getCanvas().getScreenCTM().inverse());
                groupVariableChange(() => {
                    const block = B.serialization.blocks.append({type:name(procedureParameter),x:pos.x,y:pos.y,
                        fields:{TITLE:part.name},extraState:parameterState(definition,part)},workspace);
                    if (target && (!target.connection.isConnected() || target.connection.targetBlock()?.isShadow()))
                        target.connection.connect(block.outputConnection);
                    block.select();
                });
            };
            // Hat labels and built-in input chips are both reusable sources.
            // A placed (non-shadow) chip still uses Blockly's normal move interaction.
            const bindChipCopy = (field,key,label,{active=()=>true,copyOnClick=true,originalSocket=()=>null,result=()=>null,
                pick=(x,y)=>eventSocket(key,x,y),place=(x,y,target)=>copyEventValue(key,x,y,target,result())}={}) => {
                const cloneNear = () => {
                    const r = field.getBoundingClientRect();
                    place(r.left,r.bottom+32,null);
                };
                field.addEventListener('keydown',event => {
                    if (!active() || (event.key !== 'Enter' && event.key !== ' ')) return;
                    event.stopPropagation(); event.preventDefault(); cloneNear();
                });
                field.addEventListener('pointerdown',event => {
                    if (event.button !== 0 || !active()) return;
                    event.preventDefault(); event.stopImmediatePropagation();
                    const ghost = document.createElement('div');
                    ghost.className = 'stem-event-chip-ghost';
                    ghost.textContent = typeof label === 'function' ? label() : label;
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
                        setTarget(moved && host.isConnected ? pick(e.clientX,e.clientY) : null);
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
                        if (!moved) { if (copyOnClick) cloneNear(); return; }
                        if (dest?.connection && dest.connection === originalSocket()) return;
                        if (e.clientX>=rect.left && e.clientX<rect.right && e.clientY>=rect.top && e.clientY<rect.bottom)
                            place(e.clientX,e.clientY,dest);
                    };
                    move(event);
                    document.addEventListener('pointermove',move,true);
                    document.addEventListener('pointerup',done,true);
                    document.addEventListener('pointercancel',done,true);
                },true);
            };
            const resultFields = block => block.inputList.flatMap(row=>row.fieldRow)
                .filter(field=>field instanceof EventChip && field.key);
            const mobResultName = block => {
                const picker = mobInputs[idOf(block.type)];
                const choice = block.getInputTargetBlock('ACTION_'+picker.field);
                const value = choice?.getFieldValue('MOB') || choice?.getFieldValue('TEXT');
                return typeof value === 'string' && /^[a-z0-9_:/.-]{1,128}$/i.test(value.trim())
                    ? value.trim().split(/[:/]/).at(-1)?.replaceAll('_',' ') || 'spawned mob'
                    : 'spawned mob';
            };
            const attachResultMenu = (element,source,key) => {
                if (readOnly || !layoutEnabled) return;
                const openMenu = event => {
                    const chip = source();
                    if (!chip || !key) return;
                    event.preventDefault();
                    event.stopPropagation();
                    const rect = element.getBoundingClientRect();
                    const menuEvent = event instanceof PointerEvent && (event.clientX || event.clientY) ? event
                        : new PointerEvent('contextmenu',{clientX:rect.left,clientY:rect.bottom});
                    B.ContextMenu.show(menuEvent,[{text:'Rename result…',enabled:true,
                        callback:()=>renameResult(chip,key)}],false,workspace);
                };
                element.addEventListener('contextmenu',openMenu);
                element.addEventListener('keydown',event => {
                    if (event.key === 'ContextMenu' || event.shiftKey && event.key === 'F10') openMenu(event);
                });
            };
            const resultDefault = (block,field) => field.key === 'spawned-mob' ? mobResultName(block) : field.label;
            const resultLabel = (block,field) => block.stemResultLabels?.[field.key] || resultDefault(block,field);
            const renameResult = (block,key) => {
                if (root.querySelector('.stem-variable-dialog')) return;
                const chip = resultFields(block).find(field=>field.key===key);
                if (!chip) return;
                const dialog = document.createElement('dialog');
                dialog.className = 'editor-dialog stem-variable-dialog';
                dialog.setAttribute('aria-labelledby',prefix+'result-title');
                dialog.innerHTML = `<form method="dialog">
                    <header class="dialog-head stem-variable-heading">
                        <h2 id="${prefix}result-title">Rename result</h2>
                    </header>
                    <div class="stem-variable-body">
                        <label for="${prefix}result-label">Result name</label>
                        <input id="${prefix}result-label" maxlength="48" autocomplete="off">
                        <small>Leave blank to use the default name. This doesn’t rename anything in Minecraft.</small>
                    </div>
                    <footer class="dialog-actions stem-variable-actions">
                        <button type="button" data-cancel class="button">Cancel</button>
                        <button type="submit" value="rename" class="button primary">Rename</button>
                    </footer>
                </form>`;
                const field = dialog.querySelector('input');
                const defaultName = resultDefault(block,chip);
                field.placeholder = defaultName;
                dialog.querySelector('[data-cancel]').onclick = () => dialog.close();
                field.value = block.stemResultLabels?.[key] || '';
                const previousFocus = document.activeElement;
                dialog.addEventListener('close',() => {
                    if (dialog.returnValue === 'rename' && block.workspace) {
                        const label = field.value.trim();
                        block.stemResultLabels ??= {};
                        if (validResultLabel(label)) block.stemResultLabels[key] = label;
                        else delete block.stemResultLabels[key];
                        sync();
                        input.dispatchEvent(new Event('stemcraft:script-edit',{bubbles:true}));
                    }
                    dialog.remove();
                    if (previousFocus?.isConnected) previousFocus.focus({preventScroll:true});
                },{once:true});
                root.append(dialog);
                dialog.showModal();
                field.focus();
                field.select();
            };
            const validResultLabel = label => typeof label === 'string' && label.trim().length > 0 &&
                label.length <= 48 && !/[\x00-\x1f\x7f]/.test(label);
            const draftResultLabels = (block,state) => {
                const entries = resultFields(block).filter(chip=>validResultLabel(state?.[chip.key]))
                    .map(chip=>[chip.key,state[chip.key]]);
                if (entries.length) block.stemResultLabels = Object.fromEntries(entries);
            };
            const resultSource = (reporter,key,sources) => {
                if (key === 'spawned-mob') return sources?.get(reporter.stemSpawnResult) || workspace.getAllBlocks(false)
                    .find(block=>isSpawn(idOf(block.type)) && block.stemSpawnResult===reporter.stemSpawnResult);
                for (let parent=reporter.getSurroundParent(); parent; parent=parent.getSurroundParent())
                    if (resultFields(parent).some(chip=>chip.key===key)) return parent;
                return null;
            };
            const refreshResultLabels = () => {
                const blocks = workspace.getAllBlocks(false);
                const sources = new Map(blocks.filter(block=>isSpawn(idOf(block.type))).map(block=>[block.stemSpawnResult,block]));
                for (const block of blocks) {
                    for (const field of resultFields(block)) field.updateResultName(resultLabel(block,field));
                    if (!block.stemResultReporter) continue;
                    const {key,label,field} = block.stemResultReporter;
                    const origin = resultSource(block,key,sources);
                    const source = origin && resultFields(origin).find(chip=>chip.key===key);
                    const current = source ? resultLabel(origin,source) : label;
                    if (field.getValue() !== current) field.setValue(current,false);
                }
            };
            class EventChip extends B.FieldLabel {
                constructor(key,label,hooks) { super('⠿ '+label,'stem-event-chip-text'); this.key=key; this.label=label; this.hooks=hooks; }
                updateResultName(value) {
                    if (this.getValue() !== '⠿ '+value) this.setValue('⠿ '+value,false);
                    this.getSvgRoot()?.setAttribute('aria-label','Copy '+value);
                }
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
                    field.setAttribute('aria-label',(this.hooks ? 'Copy input ' : 'Copy event ')+this.label);
                    attachResultMenu(field,()=>this.getSourceBlock(),this.key);
                    bindChipCopy(field, this.key, ()=>this.key ? resultLabel(this.getSourceBlock(),this) : this.label,this.hooks || {result:()=>this.key==='spawned-mob' ? this.getSourceBlock()?.stemSpawnResult : null});
                }
            }
            const effectAction = id => id === 'effect' || id === 'give-effect';
            const effectNumbers = new Set(['level','duration','duration-ticks','amplifier']);
            const baseEffects = ['speed','jump_boost','night_vision','slow_falling','water_breathing','fire_resistance',
                'wither','weakness','slowness'];
            const fallbackEffects = [...baseEffects,'absorption','bad_omen','blindness','conduit_power','darkness',
                'dolphins_grace','glowing','haste','health_boost','hero_of_the_village','hunger','infested',
                'instant_damage','instant_health','invisibility','levitation','luck','mining_fatigue','nausea','oozing',
                'poison','raid_omen','regeneration','resistance','saturation','strength','trial_omen','unluck','weaving','wind_charged'];
            const effectId = value => typeof value === 'string'
                ? value.trim().toLowerCase().replace(/^minecraft:/,'').replaceAll(' ','_') : '';
            const serverEffects = JSON.parse(opts['effect-choices'] || '[]');
            const knownEffects = [...new Set(serverEffects.length ? serverEffects : fallbackEffects)].sort();
            const makeEffectDropdown = id => make(id,function() {
                const options = knownEffects.map(effect=>[effect.replaceAll('_',' '),effect]);
                this.appendDummyInput().appendField(new B.FieldDropdown(options),'EFFECT');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('target'));
            });
            makeEffectDropdown('shared-effect-choice');
            makeEffectDropdown('status-effect-choice');
            const mobInputs = {
                'spawn-mob': {field:'mob', picker:'vanilla-mob-choice', choices:JSON.parse(opts['vanilla-mob-choices'] || '["chicken"]')},
                'spawn-custom-mob': {field:'custom-id', picker:'custom-mob-choice', choices:JSON.parse(opts['custom-mob-choices'] || '[]')}
            };
            for (const {picker,choices} of Object.values(mobInputs)) make(picker,function() {
                const options = choices.length ? choices.map(id=>[id.replaceAll('_',' '),id]) : [['No custom mobs loaded','']];
                this.appendDummyInput().appendField(new B.FieldDropdown(options),'MOB');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('mobs'));
            });
            const messageStyles = ['info','success','warning','error'];
            const unifiesSay = byId.get('tell')?.fields.some(field=>field.kind==='recipients');
            if (unifiesSay) make('say-all',function() {
                this.appendDummyInput().appendField('all players');
                this.setOutput(true,'StemcraftList');
                this.setStyle(styleName('list'));
            });
            registered.forEach(spec => make(spec.id,function() {
                this.setStyle(styleName(spec.category));

                const eventValues = new Map(getEventLists(spec));
                const subject = spec['event-suffix'] && ['player','npc','mob'].find(key => eventValues.has(key));
                const heading = spec['event-heading'] || (subject ? [spec.label, '{'+subject+'}'] : null);
                const eventHat = hat(spec);
                const hasHeading = Array.isArray(heading) && heading.length > 0;
                const headingKeys = new Set(hasHeading ? heading.map(part => /^\{([\w-]+)\}$/.exec(part)?.[1]) : []);
                const remainingCount = [...eventValues.keys()].filter(key => !headingKeys.has(key)).length;
                const splitValues = eventHat && (remainingCount > 1 || (hasHeading && remainingCount > 0));
                // Keep auxiliary chips visible and draggable without widening the sentence.
                const header = splitValues ? this.appendEndRowInput('HEADER') : this.appendDummyInput('HEADER');
                const headingFields = new Set();
                if (hasHeading) {
                    for (const part of heading) {
                        const controlId = /^\[\[([\w-]+)\]\]$/.exec(part)?.[1];
                        if (controlId) {
                            const control = spec.fields.find(f => f.id === controlId && ['number','choice'].includes(f.kind));
                            if (control) {
                                headingFields.add(controlId);
                                header.appendField(control.kind === 'choice'
                                    ? new B.FieldDropdown(control.choices.map(value=>[value,value])) : field(control), controlId);
                            }
                            continue;
                        }
                        const key = /^\{([\w-]+)\}$/.exec(part)?.[1];
                        if (!key) header.appendField(part);
                        else if (eventValues.has(key)) {
                            header.appendField(new EventChip(key, eventValues.get(key)));
                            eventValues.delete(key);
                        }
                    }
                } else {
                    header.appendField(spec.id==='tell' && unifiesSay ? 'say' : spec.label);
                }
                const valueRow = splitValues ? this.appendDummyInput('EVENT_VALUES') : header;
                if (!isSpawn(spec.id)) for (const [key,label] of eventValues) valueRow.appendField(new EventChip(key,label));
                if (spec['event-suffix']) header.appendField(spec['event-suffix']);
                let line = header;
                if (spec.fields.some(f => f.kind === 'event-player')) {
                    withItemPlayer(this.appendValueInput('PLAYER'));
                    if (spec.fields.some(f => f.kind === 'choice' || f.kind === 'number'))
                        line = this.appendDummyInput('DETAILS');
                }
                if (spec.id === 'give-effect') line = this.appendDummyInput('DETAILS');
                if (spec.id === 'armour-worn') this.setTooltip(
                    'Runs repeatedly while the player wears this armour. Choose 1–60 seconds or 1–1200 ticks. 20 ticks is normally one second.');
                if (['mob-tick','while-active','item-while-held','item-while-carried'].includes(spec.id))
                    this.setTooltip('Run the blocks below repeatedly while this event is active. 20 ticks is normally one second.');
                if (spec.id === 'when-ended') this.setTooltip(
                    'Runs when the player’s timer ends, but not if they leave, die or change worlds.');
                if (spec.id === 'on-item-drops') this.setTooltip(
                    'Runs when the player breaks a block. Drops is empty if nothing drops. Drag a chip to copy it.');
                if (spec.id === 'add-round-points') {
                    this.appendValueInput('NUMBER').setCheck('StemcraftNumber');
                    line = this.appendDummyInput('ROUND');
                }
                for (const f of spec.fields) {
                    if (headingFields.has(f.id)) continue;
                    if (spec.id==='tell' && unifiesSay && f.id==='message-type') continue;
                    if (effectAction(spec.id) && effectNumbers.has(f.id)) {
                        const socket = this.appendValueInput('EFFECT_'+f.id).setCheck('StemcraftNumber').appendField(f.label);
                        if (f.suffix) this.appendDummyInput().appendField(f.suffix);
                        continue;
                    }
                    const actionTypes = {'action-npc':'StemcraftNpc','action-player':['StemcraftPlayer','StemcraftItemEventPlayer'],
                        'action-message':'StemcraftText'};
                    if (Object.hasOwn(actionTypes,f.kind)) {
                        const socket = this.appendValueInput('ACTION_'+f.id).setCheck(actionTypes[f.kind]);
                        if (spec.id === 'place-workshop-block' && f.id === 'material') socket.appendField('to');
                        else if (f.label && !(f.kind === 'action-npc' && spec.label === 'Make')) socket.appendField(f.label);
                        continue;
                    }
                    if (['mob-reference','mob-equipment','mob-text'].includes(f.kind)) continue;
                    if (f.kind === 'variable-name') {
                        if (f.label) line.appendField(f.label);
                        line.appendField(variableField(),'VARIABLE');
                        addVariableMenu(this);
                        continue;
                    }
                    if (['expression','player-list','position','entity','number-value','say-value', 'text-value','heal-target','event-player','recipients','variable-value','mutable-stack'].includes(f.kind)) continue;
                    if (f.kind === 'choice') {
                        if (spec.id === 'wait' && f.id === 'unit') continue;
                        if (f.label) line.appendField(f.label);
                        line.appendField(new B.FieldDropdown(f.choices.map(value=>[value.replace(/^minecraft:/,'').replaceAll('_',' '),value])),f.id);
                        if (f.suffix) line.appendField(f.suffix);
                        continue;
                    }
                    if (f.label) line.appendField(f.label);
                    line.appendField(field(f),f.id);
                    if (f.suffix) line.appendField(f.suffix);
                }
                if (spec.id === 'set-player-list') this.setTooltip('This list belongs to this event run. Set it before a loop reads it.');
                if (spec.id === 'run-once') this.setTooltip('Runs the first time it’s reached. Resets when the player stops holding or carrying the item.');
                if (spec.id === 'run-after-cooldown') this.setTooltip('Run the blocks inside immediately, then wait this many seconds before they can run again.');
                if (spec.fields.some(f => f.kind === 'mutable-stack')) {
                    const stack = this.appendValueInput('STACK').setCheck('StemcraftMutableStack');
                    if (spec.id !== 'set-stack-amount') stack.appendField('for');
                }
                if (spec.id === 'take-open-container-items') this.setTooltip(
                    'Take real stock from the opened container. If the player cannot carry it, nothing moves.');
                if (spec.id === 'exchange-player-items') this.setTooltip(
                    'Take and give together. If either part fails, the player keeps their items.');
                if (spec.id === 'add-round-points') this.setTooltip(
                    'Give 1 to 100 whole points to the player who used the item, or the shooter when their projectile hits. They must have joined this round in the same world.');
                if (spec.id === 'set-stack-amount') this.setTooltip('Change this pending stack. Set it to 0 to remove it from Drops.');
                if (spec.id === 'clear-list') this.setTooltip('Empty a saved list. Clear Drops to stop all item drops from this break.');
                for (const id of ['subject','equipment','position','mount','colour']) {
                    const f=spec.fields.find(field=>field.id===id);
                    if (!f) continue;
                    if (f.kind==='mob-reference') this.appendValueInput('MOB_'+f.id)
                        .setCheck(['StemcraftEntity','StemcraftPlayer','StemcraftItemEventPlayer']).appendField(f.label);
                    if (f.kind==='mob-text') this.appendValueInput('MOB_'+f.id).setCheck('StemcraftText').appendField(f.label);
                    if (f.kind==='mob-equipment') this.appendValueInput('MOB_equipment')
                        .setCheck(['StemcraftItem','StemcraftLiteral']).appendField(f.label);
                }
                if (spec.fields.some(f => f.kind === 'position'))
                    this.appendValueInput('POSITION').setCheck(spec.id === 'teleport' && itemUseEditor ? 'StemcraftRespawnLocation' : 'StemcraftPosition')
                        .appendField(['teleport','teleport-entity','move-dropped-item'].includes(spec.id) ? 'to' : ['pull-player','move-player-toward'].includes(spec.id) ? 'toward' : spec.id === 'plant-workshop-plot' ? 'in approved spot at' : 'at');
                if (spec.id === 'place-workshop-block') this.moveInputBefore('POSITION','ACTION_material');
                if (spec.fields.some(f => f.kind === 'variable-value'))
                    this.appendValueInput('VARIABLE_VALUE').setCheck(['StemcraftText','StemcraftNumber',
                        'StemcraftList','StemcraftPlayer','StemcraftItemEventPlayer','StemcraftPosition','StemcraftEntity','Boolean']).appendField('to');
                if (spec.fields.some(f => f.kind === 'text-value')) this.appendValueInput('MESSAGE').setCheck('StemcraftText');
                if (['set-player-air','set-player-food','set-player-on-fire','bounce-player'].includes(spec.id))
                    this.appendValueInput('PLAYER').setCheck(['StemcraftPlayer','StemcraftItemEventPlayer']);
                if (spec.id !== 'add-round-points' && spec.fields.some(f => f.kind === 'number-value')) {
                    const number = this.appendValueInput('NUMBER').setCheck('StemcraftNumber');
                    if (spec.id === 'wait') {
                        const units = spec.fields.find(field => field.id === 'unit').choices;
                        this.appendDummyInput().appendField(new B.FieldDropdown(units.map(unit => [unit,unit])), 'unit');
                    }
                    if (spec.id === 'repeat-times') this.appendDummyInput().appendField('times');
                    if (spec.id === 'drop-item-at') number.appendField('count');
                    if (spec.id === 'leave-flame') {
                        number.appendField('for');
                        this.appendDummyInput().appendField('seconds');
                    }
                    if (['set-stack-amount','set-player-air','set-player-food','scale-mob'].includes(spec.id)) number.appendField('to');
                    if (spec.id === 'pull-player') number.appendField('strength');
                    if (spec.id === 'set-player-on-fire') {
                        number.appendField('on fire for');
                        this.appendDummyInput().appendField('seconds');
                        this.setTooltip('Sets the connected player on fire for up to 30 seconds. Protection rules can block it.');
                    }
                    if (spec.id === 'heal') {
                        this.appendValueInput('PLAYER').setCheck(itemUseEditor
                            ? ['StemcraftPlayer','StemcraftItemEventPlayer']
                            : ['StemcraftPlayer','StemcraftItemEventPlayer','StemcraftEntity']).appendField('hearts for');
                        if (!itemUseEditor) this.setTooltip('Restore hearts to a player or living mob.');
                    }
                }
                if (spec.fields.some(f => f.kind === 'recipients')) {
                    this.appendValueInput('RECIPIENTS').setCheck(['StemcraftList','StemcraftPlayer','StemcraftItemEventPlayer','StemcraftText']).appendField('to');
                }
                if (spec.fields.some(f => f.kind === 'say-value')) {
                    this.appendValueInput('MESSAGE').setCheck(['StemcraftText','StemcraftNumber','StemcraftPosition','StemcraftList',
                        'StemcraftReporter','StemcraftEntity','StemcraftPlayer','StemcraftBlock','StemcraftCategory','StemcraftLiteral','Boolean']);
                    this.setTooltip('Show a message or the value of a connected block in the player’s chat.');
                }
                if (spec.id==='tell' && unifiesSay) {
                    this.moveInputBefore('MESSAGE','RECIPIENTS');
                    this.appendDummyInput('MESSAGE_STYLE').appendField('as')
                        .appendField(new B.FieldDropdown(messageStyles.map(style=>[style,style])),'message-type');
                    this.setTooltip('Send the message to all online players, one player, a Minecraft username, or a list of players.');
                }
                if (spec.fields.some(f => f.kind === 'entity'))
                    this.appendValueInput('ENTITY').setCheck('StemcraftEntity').appendField('hearts of damage to');
                if (['effect','give-effect'].includes(spec.id)) {
                    const firstNumber = spec.fields.find(f=>effectNumbers.has(f.id));
                    if (this.getInput('PLAYER')) {
                        this.moveInputBefore('ACTION_effect','PLAYER');
                        this.getInput('PLAYER').appendField('to');
                    } else if (firstNumber) this.moveInputBefore('ACTION_effect','EFFECT_'+firstNumber.id);
                    this.setTooltip(spec.id==='effect' ? 'Give the player an effect. Pick one or connect a Text block. Instant effects only work when the item is used.'
                        : 'Give the current player an effect. Pick one or connect a Text block. Instant effects do not run from passive equipment. Inside a player loop, give it to each player.');
                }
                if (isSpawn(spec.id)) this.setTooltip(
                    'Spawn a mob in a loaded location within 16 blocks of the event. Drag the chip to use this block’s mob in the same event.');
                if (spec.id === 'on-damage') this.setTooltip(
                    'Damage from a mob or player. Damage measures the incoming hearts after your armour.');
                if (spec.fields.some(f => f.kind === 'player-list')) {
                    const input = this.appendValueInput('LIST').setCheck('StemcraftList');
                    if (spec.id === 'set-player-list') input.appendField('to');
                }
                if (spec.fields.some(f => f.kind === 'expression'))
                    this.appendValueInput('TEST').setCheck('Boolean');
                if (spec.children) {
                    // Match Scratch's reading order: if [condition] then, a C-slot,
                    // then an else divider followed by the second C-slot.
                    if (spec.id === 'if-expression') this.appendDummyInput('THEN_LABEL').appendField('then');
                    this.appendStatementInput('DO').setCheck('StemcraftStatement');
                    if (spec['else-socket']) {
                        this.appendDummyInput('ELSE_LABEL').appendField('else');
                        this.appendStatementInput('ELSE').setCheck('StemcraftStatement');
                    }
                }
                if (isSpawn(spec.id)) {
                    const result = this.appendDummyInput('SPAWN_RESULT');
                    for (const [key,label] of eventValues) result.appendField(new EventChip(key,label));
                    this.stemSpawnResult = self.crypto.randomUUID?.() || Array.from(self.crypto.getRandomValues(new Uint32Array(4)),n=>n.toString(16)).join('-');
                    // Blockly copies the extra state from the flyout, so omit flyout IDs.
                    this.saveExtraState = () => this.isInFlyout ? null : {result:this.stemSpawnResult,
                        ...(Object.keys(this.stemResultLabels || {}).length ? {labels:this.stemResultLabels} : {})};
                    this.loadExtraState = state => {
                        if (state.result) this.stemSpawnResult=state.result;
                        draftResultLabels(this,state.labels);
                    };
                }
                if (eventHat) {
                    this.hat = 'cap';
                    this.saveExtraState = () => {
                        const state = {...(this.stemLegacyCap == null ? {} : {legacyCap:this.stemLegacyCap}),
                            ...(Object.keys(this.stemResultLabels || {}).length ? {labels:this.stemResultLabels} : {})};
                        return Object.keys(state).length ? state : null;
                    };
                    this.loadExtraState = state => {
                        this.stemLegacyCap = state.legacyCap;
                        draftResultLabels(this,state.labels);
                    };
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
            const mobCountRange = new Set(['mob-count-in-range','mob-type-count-in-range']);
            const mobCountList = 'mob-type-count-in-list';
            for (const [source,reporter] of reporters) make('reporter-'+source,function() {
                if (mobCountRange.has(source) || source === mobCountList) {
                    const typed = source !== 'mob-count-in-range';
                    if (typed) this.appendValueInput('MOB_TYPE').setCheck('StemcraftText').appendField(reporter.label);
                    if (source === mobCountList)
                        this.appendValueInput('LIST').setCheck('StemcraftList').appendField('in');
                    else {
                        this.appendValueInput('RADIUS').setCheck('StemcraftNumber')
                            .appendField(typed ? 'within' : reporter.label);
                        this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('blocks of');
                    }
                    this.setInputsInline(true);
                } else if (['player-health','player-max-health','player-air','player-max-air','player-food','player-max-food'].includes(source))
                    this.appendValueInput('PLAYER').setCheck(['StemcraftPlayer','StemcraftItemEventPlayer'])
                        .appendField(source==='player-health' ? 'health of' : source==='player-max-health' ? 'maximum health of' : reporter.label);
                else if (source === 'entry-material' || source === 'entry-count')
                    this.appendValueInput('OBJECT').setCheck(source === 'entry-count' ? ['StemcraftItem'] :
                        ['StemcraftBlock','StemcraftItem','StemcraftPosition']).appendField(reporter.label);
                else this.appendDummyInput().appendField(reporter.label);
                this.setOutput(true, ({
                    'number':'StemcraftNumber','block-object':'StemcraftBlock','item-object':['StemcraftItem','StemcraftMutableStack']
                })[reporter.kind] || (source === 'entry-material' ? ['StemcraftText','StemcraftReporter'] : 'StemcraftReporter'));
                if (reporter.tooltip) this.setTooltip(reporter.tooltip);
                this.setStyle(styleName(mobCountRange.has(source) || source === mobCountList ? 'mobs' : 'reporter'));
            });
            // Visible only when restoring a saved shorthand and never offered in the toolbox.
            if (reporters.has('entry-material')) make('legacy-loop-object',function() {
                this.appendDummyInput().appendField('block or item in loop');
                this.setOutput(true,['StemcraftBlock','StemcraftItem']); this.setStyle(styleName('reporter'));
            });
            make('block-at-location',function() {
                this.appendValueInput('LOCATION').setCheck('StemcraftPosition').appendField('block at');
                this.setOutput(true,'StemcraftBlock');
                this.setStyle(styleName('blocks'));
                this.setTooltip(blockHelp['block-at-location']);
            });
            const equality = [['=','eq'],['≠','ne']];
            const relations = [['<','lt'],['≤','lte'],...equality,['≥','gte'],['>','gt']];
            make('not',function() {
                this.appendValueInput('LEFT').setCheck('Boolean').appendField('not');
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });
            make('can-player-stand',function() {
                this.appendValueInput('LOCATION').setCheck('StemcraftPosition').appendField('can a player stand at');
                this.appendDummyInput().appendField('?');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
                this.setTooltip(blockHelp['can-player-stand']);
            });
            make('location-is-solid',function() {
                this.appendValueInput('LOCATION').setCheck('StemcraftPosition');
                this.appendDummyInput().appendField('is solid');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
                this.setTooltip(blockHelp['location-is-solid']);
            });
            make('drop-location-clear',function() {
                this.appendValueInput('LOCATION').setCheck('StemcraftPosition').appendField('can drop an item at');
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
                this.setTooltip('True only for air in a loaded place inside the world border.');
            });
            for (const [symbol,op] of equality) make('position-compare-'+op,function() {
                this.appendValueInput('LEFT').setCheck('StemcraftPosition');
                this.appendValueInput('RIGHT').setCheck('StemcraftPosition')
                    .appendField(symbol);
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
                this.setTooltip('Compares all three coordinates of two positions.');
            });
            {
                for (const [symbol,op] of relations) make('number-compare-'+op,function() {
                    this.appendValueInput('LEFT').setCheck('StemcraftNumber');
                    this.appendValueInput('RIGHT').setCheck('StemcraftNumber').appendField(symbol);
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
            for (const axis of ['X','Y','Z']) make('coordinate-number-'+axis.toLowerCase(),function() {
                const limit = axis === 'Y' ? 2048 : 30000000;
                this.appendDummyInput().appendField(new B.FieldNumber(axis === 'Y' ? 64 : 0,-limit,limit),'NUMBER');
                this.setOutput(true,'StemcraftNumber');
                this.setStyle(styleName('literal'));
                this.setTooltip('Type the ' + axis + ' coordinate.');
            });
            const roundOps = [['nearest','round'],['up','round up'],['down','round down']];
            for (const [op,label] of roundOps) make('round-'+op,function() {
                this.appendValueInput('NUMBER').setCheck('StemcraftNumber').appendField(label);
                this.setOutput(true,'StemcraftNumber');
            });
            make('sqrt',function() {
                this.appendValueInput('NUMBER').setCheck('StemcraftNumber').appendField('square root of');
                this.setOutput(true,'StemcraftNumber');
                this.setTooltip('Find the number that multiplies by itself to make this number. Negative inputs have no real answer.');
            });
            const mathOps = [['add','+'],['subtract','−'],['multiply','×'],['divide','÷'],['remainder','remainder']];
            for (const [op,symbol] of mathOps) make('arithmetic-'+op,function() {
                this.appendValueInput('LEFT').setCheck('StemcraftNumber');
                this.appendValueInput('RIGHT').setCheck('StemcraftNumber').appendField(symbol);
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftNumber');
            });
            make('random-integer',function() {
                this.appendValueInput('LEFT').setCheck('StemcraftNumber').appendField('random whole number from');
                this.appendValueInput('RIGHT').setCheck('StemcraftNumber').appendField('to');
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftNumber');
                this.setTooltip('Both ends are included. Use whole numbers from −100,000 to 100,000.');
            });
            make('random-chance',function() {
                this.appendValueInput('PERCENT').setCheck('StemcraftNumber').appendField('random chance');
                this.appendDummyInput().appendField('%');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setTooltip('Rolls each time this block runs. 0% is never; 100% is always.');
            });
            const playerInputs = ['StemcraftPlayer','StemcraftItemEventPlayer'];
            for (const [id,label,output] of [['has-item','has item','Boolean'],['item-count','count of','StemcraftNumber']]) {
                make(id,function() {
                    this.appendDummyInput().appendField(label).appendField(textField('apple','Item ID such as apple or stemcraft:apple_pie.'),'ITEM');
                    this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('in inventory of');
                    this.setInputsInline(true);
                    this.setOutput(true,output);
                    this.setTooltip('Checks the selected player’s hotbar, inventory and off hand, not equipped armour.');
                });
            }
            for (const [hand,label] of [['main','main hand'],['off','off hand']]) make('held-item-'+hand,function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('item in '+label+' of');
                this.setOutput(true,['StemcraftText','StemcraftItem']);
            });
            const worldQueries = [['name','world name','StemcraftText'],
                ['dimension','dimension','StemcraftText'],['weather','weather','StemcraftText'],
                ['time','time of day in ticks','StemcraftNumber']];
            make('world-of-player',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('world of');
                this.setOutput(true,'StemcraftWorld');
            });
            make('player-team-name',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('team name of');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('target'));
                this.setTooltip('Read the player’s Minecraft scoreboard team. Returns empty text if the player is not on a team.');
            });
            make('round-team-value',function() {
                this.appendDummyInput().appendField('round team').appendField(textField('lab:race','Use the round’s key, like lab:race.'),'KEY');
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('of');
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('target'));
                this.setTooltip('Read the player’s team in this round. Returns empty text when the player has not joined.');
            });
            make('player-progress-value',function() {
                this.appendDummyInput().appendField('progress').appendField(textField('museum:tour','Use a name like museum:tour.'),'KEY');
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('of');
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('target'));
                this.setTooltip('Read progress for the player who started this event. A key you have not set yet is empty text.');
            });
            make('is-player-crouching',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs);
                this.appendDummyInput().appendField('is crouching?');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('target'));
                this.setTooltip('True while this player is using the sneak control. Connect a player chip from an event or loop.');
            });
            make('has-effect',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs);
                this.appendValueInput('EFFECT').setCheck('StemcraftText').appendField('has effect');
                this.appendDummyInput().appendField('?');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('target'));
                this.setTooltip('True if this player currently has the named Minecraft status effect. An unknown effect is false.');
            });
            make('is-player-online',function() {
                this.appendValueInput('NAME').setCheck('StemcraftText').appendField('is player');
                this.appendDummyInput().appendField('online?');
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
            });
            make('world-entry',function() {
                this.appendDummyInput().appendField('current world in loop');
                this.setOutput(true,'StemcraftWorld');
                this.setStyle(styleName('world'));
                this.setTooltip('The world currently being processed in a loop over loaded worlds.');
            });
            make('world-named',function() {
                this.appendValueInput('NAME').setCheck('StemcraftText').appendField('world named');
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftWorld');
            });
            for (const [query,label,output] of worldQueries) make('world-'+query,function() {
                this.appendValueInput('WORLD').setCheck('StemcraftWorld').appendField(label+' of');
                this.setOutput(true,output);
                if (query==='time') this.setTooltip('0 to 23999 ticks. Noon is 6000; midnight is 18000.');
            });
            make('biome-at-player',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('biome at');
                this.setOutput(true,'StemcraftText');
            });
            make('literal',function() {
                this.appendDummyInput().appendField(textField('gravel','One Minecraft material ID, such as gravel.'),'TEXT');
                this.setOutput(true,'StemcraftLiteral');
                this.setStyle(styleName('literal'));
            });

            make('text',function() {
                this.appendDummyInput().appendField(new B.FieldTextInput('iron_ore', value => value.slice(0,itemUseEditor ? 512 : 100)),'TEXT');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('values'));
            });
            const textOps = {
                uppercase: ['StemcraftText', [['text','uppercase']]],
                lowercase: ['StemcraftText', [['text','lowercase']]],
                trim: ['StemcraftText', [['text','trim spaces from']]],
                'title-case': ['StemcraftText', [['text','title case']]],
                'text-length': ['StemcraftNumber', [['text','length of']]],
                'find-text': ['StemcraftNumber', [['search','find'],['text','in']]],
                'character-at': ['StemcraftText', [['index','letter'],['text','of']]],
                'number-as-text': ['StemcraftText', [['number','as text']]],
                substring: ['StemcraftText', [['text','substring of'],['start','from letter'],['end','through']]],
                join: ['StemcraftText', [['text','join'],['other','and']]]
            };
            const textOpNumericInput = key => ['index','start','end','number'].includes(key);
            for (const [id,[output,inputs]] of Object.entries(textOps)) make('string-'+id,function() {
                for (const [key,label] of inputs) this.appendValueInput(key)
                    .setCheck(textOpNumericInput(key) ? 'StemcraftNumber' : 'StemcraftText').appendField(label);
                this.setOutput(true,output);
                this.setInputsInline(true);
                this.setStyle(styleName('text'));
                const tips = {'find-text':'Find the first exact match. Letters start at 1. If not found, returns 0.',
                    'character-at':'Letter positions start at 1. If there is no letter there, returns empty text.',
                    substring:'Copy the text from the first letter number through the last, including both.'};
                if (tips[id]) this.setTooltip(tips[id]);
            });
            make('text-in-list',function() {
                this.appendValueInput('TEXT_SOURCE').setCheck('StemcraftText');
                this.appendValueInput('LIST').setCheck('StemcraftList').appendField('is in');
                this.setInputsInline(true); this.setOutput(true,'Boolean'); this.setStyle(styleName('condition'));
                this.setTooltip('Checks for an exact text entry, ignoring uppercase or lowercase letters.');
            });
            for (const [id,label] of [['any-list-items-in','any'],['all-list-items-in','all']]) make(id,function() {
                this.appendValueInput('LEFT_LIST').setCheck('StemcraftList').appendField(label);
                this.appendValueInput('RIGHT_LIST').setCheck('StemcraftList').appendField('items are in');
                this.setInputsInline(true); this.setOutput(true,'Boolean'); this.setStyle(styleName('condition'));
                this.setTooltip(label==='any' ? 'True if at least one entry is also in the second list.'
                    : 'True if every entry is in the second list. True if the first list is empty.');
            });
            make('player-effects',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('effects of');
                this.setOutput(true,'StemcraftList');
                this.setStyle(styleName('target'));
                this.setTooltip('Lists the Minecraft IDs of the effects currently on this player.');
            });
            make('split-text',function() {
                this.appendValueInput('TEXT_SOURCE').setCheck('StemcraftText').appendField('split');
                this.appendValueInput('SEPARATOR').setCheck('StemcraftText').appendField('by');
                this.setInputsInline(true);
                this.setOutput(true,'StemcraftList');
                this.setStyle(styleName('list'));
                this.setTooltip('Splits text wherever the exact separator appears. Returns up to 24 parts.');
            });
            make('random-text-from-list',function() {
                this.appendValueInput('LIST').setCheck('StemcraftList').appendField('random text from');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('list'));
                this.setTooltip('Picks one text entry at random. Returns empty text if there are no text entries.');
            });
            make('current-player',function() {
                this.appendDummyInput().appendField('current player');
                this.setOutput(true,'StemcraftPlayer');
                this.setTooltip('The player in the current loop, or the player who started the script outside a loop.');
                this.setStyle(styleName('target'));
            });
            make('player-name',function() {
                this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('name of');
                this.setOutput(true,'StemcraftText');
                this.setTooltip('Gets the player’s Minecraft username.');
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
            const comparisonTypes = {StemcraftNumber:'number',StemcraftText:'text',StemcraftPosition:'position'};
            for (const [symbol,op] of equality) make('compare-'+op,function() {
                const types = Object.keys(comparisonTypes);
                this.appendValueInput('LEFT').setCheck(types);
                this.appendValueInput('RIGHT').setCheck(types).appendField(symbol);
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setTooltip('Compare two numbers, two pieces of text or two locations. Text is case-sensitive.');
                this.setStyle(styleName('condition'));
            });
            // Keep the old block IDs so local drafts and existing scripts still open.
            for (const [symbol,op] of equality) make('text-equals-'+op,function() {
                this.appendValueInput('LEFT').setCheck('StemcraftText');
                this.appendValueInput('RIGHT').setCheck('StemcraftText')
                    .appendField(symbol);
                this.setInputsInline(true);
                this.setOutput(true,'Boolean');
                this.setStyle(styleName('condition'));
            });

            if (itemUseEditor) {
                make('has-respawn-point',function() {
                    withItemPlayer(this.appendValueInput('PLAYER'));
                    this.appendDummyInput().appendField('has a respawn point');
                    this.setInputsInline(true);
                    this.setOutput(true,'Boolean');
                    this.setStyle(styleName('condition'));
                });
                make('respawn-point',function() {
                    withItemPlayer(this.appendValueInput('PLAYER')).appendField('respawn point of');
                    this.setInputsInline(true);
                    this.setOutput(true,['StemcraftPosition','StemcraftRespawnLocation']);
                    this.setStyle(styleName('values'));
                });
            }
            make('category-value',function() {
                this.appendDummyInput().appendField('category')
                    .appendField(textField('#ore','A category such as #ore or #logs. This is not a list.'),'TEXT');
                this.setOutput(true,'StemcraftCategory');
                this.setStyle(styleName('literal'));
            });

            const eventLists = new Map(registered.flatMap(getEventLists));
            for (const [key,label] of eventLists) make(eventBlockId(key),function() {
                const field = new B.FieldLabel(label);
                this.appendDummyInput().appendField(field);
                this.stemResultReporter = {key,label,field};
                this.setOutput(true,eventOutputs(key));
                this.setStyle(styleName('chip'));
                if (key==='spawned-mob') {
                    this.saveExtraState=()=>this.stemSpawnResult ? {result:this.stemSpawnResult} : null;
                    this.loadExtraState=state=>{this.stemSpawnResult=state.result;};
                }
                this.setTooltip(key==='spawned-mob' ? 'The mob made by the spawn block this chip came from.'
                    : 'Reads this event’s '+label.toLowerCase()+'. Drag it from the event or an input.');
                if (readOnly) return;
                const initSvg = this.initSvg;
                this.initSvg = function(...args) {
                    const result = initSvg.apply(this,args);
                    const svg = this.getSvgRoot();
                    if (svg && !this.isInFlyout && !svg.classList.contains('stem-event-output-chip')) {
                        svg.classList.add('stem-event-output-chip');
                        attachResultMenu(svg,()=>resultSource(this,key),key);
                        bindChipCopy(svg,key,()=>field.getValue(),{
                            active:()=>this.isShadow() && !!this.outputConnection?.targetConnection,
                            copyOnClick:false, originalSocket:()=>this.outputConnection?.targetConnection
                        });
                    }
                    return result;
                };
            });
            if (eventLists.has('damager')) for (const kind of ['mob','player']) make('entity-kind-'+kind,function() {
                this.appendValueInput('ENTITY').setCheck('StemcraftEntity');
                this.appendDummyInput().appendField('is a '+kind);
                this.setOutput(true,'Boolean'); this.setInputsInline(true); this.setStyle(styleName('condition'));
            });
            make('slime-size',function() {
                this.appendValueInput('MOB').setCheck('StemcraftEntity').appendField('slime size of');
                this.setOutput(true,'StemcraftNumber');
            });
            make('mob-tag',function() {
                this.appendValueInput('MOB').setCheck('StemcraftEntity').appendField('tag of');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('mobs'));
                this.setTooltip('A tag stays with this mob while it exists. Returns empty text for an untagged mob.');
            });
            make('custom-mob-id',function() {
                this.appendValueInput('MOB').setCheck('StemcraftEntity').appendField('custom ID of');
                this.setOutput(true,'StemcraftText');
                this.setStyle(styleName('mobs'));
                this.setTooltip('Returns its pack/mob ID, or empty text for a normal Minecraft mob.');
            });
            if (byId.has('spawn-mob')) {
                make('entry-mob',function() {
                    this.appendDummyInput().appendField('current mob in loop');
                    this.setOutput(true,'StemcraftEntity'); this.setStyle(styleName('chip'));
                });
                make('mob-exists',function() {
                    this.appendValueInput('MOB_subject').setCheck('StemcraftEntity').appendField('mob exists?');
                    this.setOutput(true,'Boolean'); this.setStyle(styleName('mobs'));
                });
                make('mobs-in-range',function() {
                    this.appendValueInput('RADIUS').setCheck(['StemcraftNumber','StemcraftText']).appendField('mobs within');
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('blocks of');
                    this.setOutput(true,'StemcraftList'); this.setStyle(styleName('mobs')); this.setInputsInline(true);
                    this.setTooltip('Lists up to 24 live mobs within 1–32 blocks of the location. Type a number or connect a Number or numeric Text block.');
                });
            }
            const hasPlayerLists = registered.some(s => s.fields.some(f => ['player-list','recipients'].includes(f.kind)));
            make('world-list',function() {
                this.appendDummyInput().appendField('loaded worlds');
                this.setOutput(true,'StemcraftList');
                this.setStyle(styleName('world'));
            });
            if (hasPlayerLists) {
                for (const [id,label] of [['online-players','online players'],['empty-list','empty list']]) {
                    make(id,function() {
                        this.appendDummyInput().appendField(label);
                        this.setOutput(true,'StemcraftList');
                        this.setStyle(styleName('list'));
                    });
                }
                make('named-list',function() {
                    this.appendDummyInput().appendField('list').appendField(textField('nearby','Use the same name as in set list.'),'NAME');
                    this.setOutput(true,'StemcraftList');
                    this.setStyle(styleName('list'));
                });
                make('players-in-world',function() {
                    this.appendValueInput('WORLD').setCheck('StemcraftWorld').appendField('players in');
                    this.setOutput(true,'StemcraftList'); this.setStyle(styleName('target'));
                    this.setTooltip('Lists all online players in the connected world. Does not load worlds.');
                });
                for (const other of [false,true]) make(other ? 'other-players-in-range':'players-in-range',function() {
                    this.appendValueInput('RADIUS').setCheck('StemcraftNumber').appendField(other ? 'other players within':'players within');
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField('blocks of');
                    this.setInputsInline(true);
                    this.setOutput(true,'StemcraftList');
                    this.setTooltip('“Other players” leaves out the player who started the script.');
                    this.setStyle(styleName('target'));
                });
            }
            {
                make('location-of',function() {
                    this.appendValueInput('OBJECT').setCheck([
                        'StemcraftPlayer','StemcraftItemEventPlayer','StemcraftBlock','StemcraftItem','StemcraftEntity','StemcraftNpc'
                    ]).appendField('location of');
                    this.setOutput(true,'StemcraftPosition');
                    this.setTooltip('A player, placed block, held or dropped item, mob or NPC. A plain item ID has no location.');
                });
                make('coordinates',function() {
                    for (const axis of ['x','y','z'])
                        this.appendValueInput(axis.toUpperCase()).setCheck('StemcraftNumber')
                            .appendField(axis === 'x' ? 'location x' : axis);
                    this.setInputsInline(true);
                    this.setTooltip('Type numbers or connect Number blocks for X, Y and Z. This location has no specified world.');
                    this.setOutput(true,'StemcraftPosition');
                    this.setStyle(styleName('literal'));
                });
            }

            {
                for (const axis of ['x','y','z']) make('coordinate-'+axis,function() {
                    this.appendValueInput('POSITION').setCheck('StemcraftPosition').appendField(axis.toUpperCase()+' of');
                    this.setInputsInline(true); this.setOutput(true,'StemcraftNumber'); this.setStyle(styleName('values'));
                });
                make('distance',function() {
                    this.appendValueInput('LEFT').setCheck('StemcraftPosition').appendField('distance from');
                    this.appendValueInput('RIGHT').setCheck('StemcraftPosition').appendField('to');
                    this.setInputsInline(true); this.setOutput(true,'StemcraftNumber');
                    this.setTooltip('Straight-line distance in blocks between two positions.');
                });
                make('in-front',function() {
                    this.appendValueInput('STEPS').setCheck('StemcraftNumber').appendField('location');
                    this.appendValueInput('PLAYER').setCheck(playerInputs).appendField('blocks ahead of');
                    this.setOutput(true,'StemcraftPosition');
                    this.setStyle(styleName('positions'));
                    this.setInputsInline(true);
                    this.setTooltip('Looks in the closest horizontal direction. Use a negative number to go behind the player.');
                });
                make('safe-standing-spot',function() {
                    this.appendValueInput('BASE').setCheck('StemcraftPosition').appendField('find a safe standing spot near');
                    this.appendValueInput('RADIUS').setCheck('StemcraftNumber').appendField('within');
                    this.appendDummyInput().appendField('blocks');
                    this.setInputsInline(true); this.setOutput(true,'StemcraftPosition'); this.setStyle(styleName('positions'));
                });
                make('offset-position',function() {
                    this.appendValueInput('BASE').setCheck('StemcraftPosition').appendField('offset');
                    for (const axis of ['x','y','z'])
                        this.appendValueInput(axis.toUpperCase()).setCheck('StemcraftNumber').appendField(axis);
                    this.setInputsInline(true); this.setOutput(true,'StemcraftPosition'); this.setStyle(styleName('values'));
                });
            }
            if (variablesEnabled) {
                make('get-variable',function() {
                    // Keep the saved VARIABLE field so existing scripts and drafts reopen unchanged.
                    const label = new B.FieldLabelSerializable(sortedVariables()[0] ?? '');
                    label.setValidator(value => {
                        if (!validVariable(value)) return null;
                        variableNames.add(value);
                        return value;
                    });
                    this.appendDummyInput().appendField(label,'VARIABLE');
                    addVariableMenu(this);
                    this.setOutput(true,['StemcraftText','StemcraftNumber','Boolean','StemcraftList','StemcraftPosition','StemcraftEntity']);
                    if (rootType === 'active-for') this.setTooltip('This variable is shared by this item’s hats for one use. Each use starts fresh.');
                    this.setStyle(styleName('variable'));
                });
                if (byId.has('unset-variable')) make('variable-is-unset',function() {
                    this.appendDummyInput().appendField(variableField(),'VARIABLE').appendField('is unset');
                    addVariableMenu(this);
                    this.setOutput(true,'Boolean');
                    this.setStyle(styleName('variable'));
                });
                make('type-of-variable',function() {
                    this.appendDummyInput().appendField('type of').appendField(variableField(),'VARIABLE');
                    addVariableMenu(this);
                    this.setOutput(true,'StemcraftText');
                    this.setStyle(styleName('variable'));
                });
                make('boolean-value',function() {
                    this.appendDummyInput().appendField(new B.FieldDropdown([['true','true'],['false','false']]),'FLAG');
                    this.setOutput(true,'Boolean');
                    this.setStyle(styleName('condition'));
                });
            }

            if (eventLists.has('npc')) {
                make('npc-name',function() {
                    this.appendValueInput('NPC').setCheck('StemcraftNpc').appendField('name of NPC');
                    this.setOutput(true,'StemcraftText');
                });
            }
            const fromEffectText = (value,ordinary=itemUseEditor) => {
                const key=effectId(value);
                return knownEffects.includes(key)
                    ? {shadow:{type:name(ordinary ? 'status-effect-choice' : 'shared-effect-choice'),fields:{EFFECT:key}}}
                    : typeof value === 'string' ? shadowLiteral(value,'text') : fromText(value);
            };
            const mobChoice = (id, value) => {
                if (typeof value !== 'string') return null;
                const normalized = value.trim().toLowerCase();
                const key = id === 'spawn-mob' ? normalized.replace(/^minecraft:/,'').replaceAll(' ','_') : normalized;
                return mobInputs[id].choices.includes(key) ? key : null;
            };
            const mobDefault = id => {
                const {choices} = mobInputs[id];
                return id === 'spawn-mob' && choices.includes('chicken') ? 'chicken' : choices[0] ?? '';
            };
            const mobShadow = (id, value = mobDefault(id)) =>
                ({type:name(mobInputs[id].picker),fields:{MOB:value}});
            const fromMobType = (value,id) => {
                const key = mobChoice(id,value);
                if (key != null || (value === '' && !mobInputs[id].choices.length)) return {shadow:mobShadow(id,key ?? mobDefault(id))};
                // Keep typed or computed values without losing the dropdown underneath.
                const text = fromText(value);
                return {shadow:mobShadow(id),block:text.block ?? text.shadow};
            };
            const numericSocket = (value,initial) => ({...numberShadow(initial),...fromNumber(value)});
            const toolBlock = (id,fields,inputs) => {
                const effectDefaults = effectAction(id) ? Object.fromEntries((byId.get(id)?.fields || [])
                    .filter(field=>effectNumbers.has(field.id))
                    .map(field=>['EFFECT_'+field.id,numberShadow(field.initial)])) : {};
                const textDefaults = Object.fromEntries((byId.get(id)?.fields || [])
                    .filter(field => field.kind === 'action-message' && typeof field.initial === 'string')
                    .map(field => ['ACTION_'+field.id,effectAction(id) && field.id === 'effect'
                        ? fromEffectText(field.initial,id === 'effect')
                        : mobInputs[id]?.field === field.id ? {shadow:mobShadow(id,mobChoice(id,field.initial) ?? mobDefault(id))}
                        : shadowLiteral(field.initial,'text')]));
                const sockets = {...textDefaults,...effectDefaults,...inputs};
                return {kind:'block',type:name(id),...(fields ? {fields} : {}),
                    ...(Object.keys(sockets).length ? {inputs:sockets} : {})};
            };
            const variablePalette = () => {
                const names = sortedVariables();
                const makeVariable = {kind:'button',text:'+ Make a variable',callbackkey:'stem-variable-make',
                    'web-class':'stem-make-variable'};
                if (!names.length) return [makeVariable];
                const shared = ['set-variable', ...(byId.has('unset-variable') ? ['unset-variable'] : []),
                    'type-of-variable', ...(byId.has('unset-variable') ? ['variable-is-unset'] : [])];
                return [makeVariable,
                    ...names.map(VARIABLE => toolBlock('get-variable',{VARIABLE})),
                    {kind:'sep',gap:12},
                    ...shared.map(id => toolBlock(id,{VARIABLE:names[0]}))];
            };
            const shadowLiteral = (text,kind='literal') => ({shadow:{type:name(kind),fields:{TEXT:text}}});
            const numberShadow = number => ({shadow:{type:name('number'),fields:{NUMBER:number}}});
            const coordinateShadow = (axis,number) =>
                ({shadow:{type:name('coordinate-number-'+axis.toLowerCase()),fields:{NUMBER:number}}});
            const fromCoordinate = (axis,value) => typeof value === 'number' ? coordinateShadow(axis,value) : fromNumber(value);
            const categoryOf = spec => ({
                'spawn-mob':'mobs','deal-damage':'mobs','plant-flower':'blocks',
                'multiply-drops':'drops','scale-entry-count':'items'
            })[spec.id] || (spec.fields.some(f=>f.kind==='action-npc') ? 'npcs' : spec.category);
            const toolOptions = Object.entries({event:'Events',control:'Control',condition:'Logic',math:'Maths',text:'Text',target:'Players',inventory:'Inventory',
                    items:'Items',blocks:'Blocks',drops:'Drops',mobs:'Mobs',npcs:'NPCs',world:'World',positions:'Locations',
                    list:'Lists',variable:'Variables',procedure:'My Blocks',values:'Values',action:'Actions'})
                .map(([kind,label]) => {
                    let contents = registered.filter(s => categoryOf(s) === kind && !['multiply-drops','scale-entry-count'].includes(s.id)
                        && (!unifiesSay || s.id !== 'say')).map(spec => spec.id === 'tell'
                        ? toolBlock(spec.id,null,{MESSAGE:shadowLiteral('Hello!','text'),...(unifiesSay ? {RECIPIENTS:{shadow:{type:name('say-all')}}} : {})})
                        : spec.id==='say' || spec.fields.some(f=>f.kind==='recipients')
                        ? toolBlock(spec.id,null,{MESSAGE:shadowLiteral('Power activated!','text')})
                        : spec.id === 'colour-sheep' ? toolBlock(spec.id,null,{MOB_colour:shadowLiteral('white','text')})
                        : spec.id === 'equip-mob' ? toolBlock(spec.id,null,{MOB_equipment:shadowLiteral('golden_helmet')})
                        : ['replace-drops','add-to-drops'].includes(spec.id) ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                        : spec.id === 'leave-flame' ? toolBlock(spec.id,null,{NUMBER:numberShadow(2)})
                        : ['drop-item-at','add-round-points'].includes(spec.id) ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                        : spec.id === 'repeat-times' ? toolBlock(spec.id,null,{NUMBER:numberShadow(6)})
                        : spec.id === 'wait' ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                        : spec.id === 'pull-player' ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                        : spec.id === 'set-stack-amount' ? toolBlock(spec.id,null,{NUMBER:numberShadow(0)})
                        : spec.id === 'scale-mob' ? toolBlock(spec.id,null,{NUMBER:numberShadow(2)})
                        : spec.id === 'set-player-on-fire' ? toolBlock(spec.id,null,{NUMBER:numberShadow(5)})
                        : ['set-player-air','set-player-food'].includes(spec.id)
                            ? toolBlock(spec.id,null,{NUMBER:numberShadow(spec.id==='set-player-air' ? 300 : 20)})
                        : spec.id === 'heal'
                            ? toolBlock(spec.id,null,{NUMBER:numberShadow(1)})
                            : toolBlock(spec.id));
                    if (kind === 'variable' && variablesEnabled) contents = variablePalette();
                    if (kind === 'procedure' && proceduresEnabled) contents = [{kind:'button',text:'Make a Block',callbackkey:'stem-procedure-make'}];
                    if (kind === 'condition' && variablesEnabled) contents.push(toolBlock('boolean-value'));
                    if (kind === 'text' && variablesEnabled && extensionOnly)
                        contents.push(toolBlock('text',{TEXT:'Hello'}));
                    if (kind === 'text' && !extensionOnly) {
                        contents.push(toolBlock('text',{TEXT:'Hello!'}));
                        for (const [id,[,inputs]] of Object.entries(textOps)) {
                            contents.push(toolBlock('string-'+id,null,Object.fromEntries(inputs.map(([key])=>[
                                key,textOpNumericInput(key) ? numberShadow(key==='end' ? 3 : 1) :
                                    shadowLiteral(({search:'lo',other:'world'})[key] || 'Hello','text')
                            ]))));
                        }
                    }
                    if (kind === 'mobs' && byId.has('spawn-mob'))
                        contents.push(toolBlock('mob-exists'),toolBlock('mobs-in-range',null,{RADIUS:numberShadow(6)}),toolBlock('entry-mob'),toolBlock('custom-mob-id'),toolBlock('mob-tag'),toolBlock('slime-size'));
                    if (kind === 'condition' && hasPlayerLists) contents.push(
                        toolBlock('text-in-list',null,{TEXT_SOURCE:shadowLiteral('wither','text')}),
                        toolBlock('any-list-items-in'),toolBlock('all-list-items-in'));
                    if (kind === 'list' && hasPlayerLists) contents.push(
                        toolBlock('split-text',null,{TEXT_SOURCE:shadowLiteral('wither|weakness|slowness','text'),SEPARATOR:shadowLiteral('|','text')}),
                        toolBlock('random-text-from-list'));
                    if (extensionOnly) return {kind:'category',name:label,category:kind,colour:categoryColour(kind),contents};
                    if (kind === 'positions') contents.push(toolBlock('location-of'),toolBlock('coordinates',null,{X:coordinateShadow('X',0),Y:coordinateShadow('Y',64),Z:coordinateShadow('Z',0)}),...['x','y','z'].map(axis=>toolBlock('coordinate-'+axis)),
                        toolBlock('offset-position',null,{X:numberShadow(0),Y:numberShadow(0),Z:numberShadow(0)}),toolBlock('in-front',null,{STEPS:numberShadow(1)}),toolBlock('distance'),toolBlock('safe-standing-spot',null,{RADIUS:numberShadow(2)}),toolBlock('can-player-stand'));
                    if (kind === 'math') contents.push(toolBlock('number',{NUMBER:4}),
                        ...mathOps.map(([op])=>toolBlock('arithmetic-'+op,null,{LEFT:numberShadow(4),RIGHT:numberShadow(2)})),
                        ...roundOps.map(([op])=>toolBlock('round-'+op,null,{NUMBER:numberShadow(3.6)})),
                        toolBlock('sqrt',null,{NUMBER:numberShadow(9)}),
                        toolBlock('random-integer',null,{LEFT:numberShadow(1),RIGHT:numberShadow(4)}),
                        toolBlock('random-chance',null,{PERCENT:numberShadow(25)}));
                    if (kind === 'condition') contents.push(toolBlock('drop-location-clear'),toolBlock('location-is-solid'),
                        ...equality.map(([,op])=>toolBlock('compare-'+op)),
                        ...relations.filter(([,op])=>!['eq','ne'].includes(op))
                            .map(([,op])=>toolBlock('number-compare-'+op,null,{LEFT:numberShadow(1),RIGHT:numberShadow(4)})));
                    if (kind === 'world') contents.unshift(...worldQueries.map(([query])=>toolBlock('world-'+query)),
                        toolBlock('biome-at-player'),toolBlock('world-of-player'),toolBlock('world-named',null,{NAME:shadowLiteral('','text')}),
                        toolBlock('world-list'),...(hasPlayerLists ? [toolBlock('world-entry')] : []));
                    if (kind === 'items') contents.push(toolBlock('held-item-main'),toolBlock('held-item-off'));
                    if (kind === 'target') {
                        contents.push(toolBlock('player-name'),toolBlock('is-player-crouching'),
                            toolBlock('has-effect',null,{EFFECT:fromEffectText('minecraft:jump_boost',true)}),
                            toolBlock('player-effects'),toolBlock('player-team-name'),toolBlock('round-team-value'));
                        if (!itemUseEditor) contents.push(toolBlock('player-progress-value'));
                    }
                    for (const [id,reporter] of reporters) {
                        const category = ({'entry-material':'items','entry-count':'items','entry-item':'items','entry-block':'blocks'})[id]
                            || reporter.category || 'values';
                        if (category === kind) contents.push(toolBlock('reporter-'+id,null,
                            mobCountRange.has(id) ? {RADIUS:numberShadow(6),
                                ...(id === 'mob-type-count-in-range' ? {MOB_TYPE:shadowLiteral('turtle','text')} : {})}
                                : id === mobCountList ? {MOB_TYPE:shadowLiteral('turtle','text')} : undefined));
                    }
                    if (itemUseEditor) {
                        if (kind === 'list' && hasPlayerLists) contents.push(toolBlock('online-players'),toolBlock('empty-list'),toolBlock('named-list'));
                        if (kind === 'target' && hasPlayerLists) contents.push(toolBlock('current-player'),
                            toolBlock('players-in-range',null,{RADIUS:numberShadow(5)}),toolBlock('other-players-in-range',null,{RADIUS:numberShadow(5)}),toolBlock('players-in-world'));
                        if (kind === 'target') contents.push(toolBlock('has-respawn-point'),toolBlock('is-player-online'),toolBlock('respawn-point'));
                        return {kind:'category',name:label,category:kind,colour:categoryColour(kind),contents};
                    }
                    if (kind === 'target' && hasPlayerLists) contents.push(toolBlock('players-in-range',null,{RADIUS:numberShadow(5)}),toolBlock('other-players-in-range',null,{RADIUS:numberShadow(5)}),toolBlock('players-in-world'));
                    if (kind === 'list' && hasPlayerLists) contents.push(toolBlock('online-players'),toolBlock('empty-list'));
                    if (kind === 'target') contents.push(toolBlock('is-player-online'));
                    if (eventLists.has('npc') && kind === 'npcs') contents.push(toolBlock('npc-name'));
                    if (kind === 'inventory') contents.push(toolBlock('has-item'),toolBlock('item-count'));
                    if (kind === 'blocks') contents.push(toolBlock('block-at-location'));
                    if (kind === 'target') contents.push(toolBlock('current-player'));
                    if (kind === 'list' && hasPlayerLists) contents.push(toolBlock('named-list'));
                    if (eventLists.has('damager') && kind === 'mobs') contents.push(toolBlock('entity-kind-mob'));
                    if (eventLists.has('damager') && kind === 'target') contents.push(toolBlock('entity-kind-player'));
                    if (kind === 'condition') contents = contents.concat(
                        [{kind:'sep',gap:12}, toolBlock('and'),toolBlock('or'),toolBlock('not'),
                         toolBlock('category',null,{VALUE:shadowLiteral('#ore','category-value')})]);
                    if (kind === 'values') contents = contents.concat(
                        [toolBlock('object-name'),toolBlock('object-type')],
                         toolBlock('text',{TEXT:'iron_ore'}), toolBlock('category-value',{TEXT:'#ore'}));
                    return {kind:'category',name:label,category:kind,colour:categoryColour(kind),contents};
                }).filter(category => category.contents.length);

            for (const {category,contents} of toolOptions) {
                for (const block of contents) if (block.kind === 'block') categoryByType.set(block.type,category);
            }
            if (!readOnly) registerContinuousToolbox(B);
            registerRenderer(B);
            workspace = B.inject(host, {
                renderer:rendererName, theme:getTheme(B), readOnly,
                plugins:readOnly ? undefined : {toolbox:continuousToolbox,metricsManager:overlayMetrics,
                    flyoutsVerticalToolbox:searchableFlyout}, toolbox:readOnly ? undefined :
                    {kind:'categoryToolbox',contents:toolOptions.map(({category,...option}) => option)},
                media:'/assets/vendor/blockly/media/', sounds:false, trashcan:false, comments:false,
                grid:{spacing:24,length:2,colour:'#d2d3d8',snap:false},
                move:{scrollbars:true,drag:true,wheel:true},
                zoom:{controls:true,wheel:false,startScale:0.72,minScale:0.45,maxScale:1.6,scaleSpeed:1.15}
            });
            if (collectReference) {
                const entries = new Map();
                const add = (category, definition) => {
                    if (!definition?.type || entries.has(definition.type)) return;
                    entries.set(definition.type, {category, definition});
                    for (const socket of Object.values(definition.inputs || {})) {
                        for (const part of [socket.shadow, socket.block]) {
                            const id = exactBlockIds.get(part?.type);
                            // Coordinate inputs use individual styled copies of Number.
                            if (part && !id?.startsWith('coordinate-number-'))
                                add(id?.includes('choice') || id?.includes('picker') ? category : 'Values', part);
                        }
                    }
                };
                for (const group of toolOptions)
                    for (const definition of group.contents)
                        if (definition.kind === 'block') add(group.name, definition);
                if (variablesEnabled) for (const definition of variablePalette())
                    if (definition.kind === 'block') add('Variables', definition);
                if (proceduresEnabled) for (const id of [defineProcedure,callProcedure,callResult,procedureParameter,procedureReturn])
                    add('My Blocks',{type:name(id)});
                for (const [key] of eventLists) add('Event values',{type:name(eventBlockId(key))});
                if (registered.some(spec => isSpawn(spec.id))) add('Event values',{type:name(eventBlockId('spawned-mob'))});
                const typeLabel = type => ({
                    Boolean:'True / false', StemcraftText:'Text', StemcraftNumber:'Number',
                    StemcraftList:'List', StemcraftPosition:'Location', StemcraftRespawnLocation:'Bed respawn location',
                    StemcraftPlayer:'Player', StemcraftItemEventPlayer:'Player', StemcraftEntity:'Entity',
                    StemcraftNpc:'NPC', StemcraftBlock:'Block', StemcraftItem:'Item stack',
                    StemcraftMutableStack:'Editable drop stack', StemcraftWorld:'World',
                    StemcraftCategory:'Block category', StemcraftLiteral:'Material or ID',
                    StemcraftReporter:'Value', StemcraftStatement:'Blocks'
                })[type] || type;
                const types = connection => [...new Set((connection.getCheck() || []).map(typeLabel))].join(' or ') || 'Any value';
                const rows = [];
                B.Events.disable();
                try {
                    for (const {category,definition} of entries.values()) {
                        const id = exactBlockIds.get(definition.type);
                        if (!id || !B.Blocks[definition.type]) continue;
                        const {kind: ignored,...state} = definition;
                        const block = B.serialization.blocks.append(state,workspace,{recordUndo:false});
                        try {
                            const spec = byId.get(id);
                            const event = spec && hat(spec);
                            const heading = spec?.['event-heading']?.map(part =>
                                part.replace(/^\{([^}]+)\}$/g,(_,key)=>spec['event-values']?.[key] || key)
                                    .replace(/^\[\[([^\]]+)\]\]$/g,(_,key)=>'['+(spec.fields.find(field=>field.id===key)?.initial ?? key)+']')).join(' ');
                            const title = ({'get-variable':'Read a variable', 'procedure-result':'Call My Block for a result',
                                'procedure-parameter':'My Block input', 'call-procedure':'Call My Block'})[id];
                            const label = title || heading || block.toString(undefined,'[ ]') || spec?.label || id;
                            const slots = block.inputList.flatMap(socket => {
                                if (!socket.connection || socket.type !== B.inputs.inputTypes.VALUE) return [];
                                const caption = socket.fieldRow.map(field=>field.getText()).filter(Boolean).join(' ');
                                return [(caption ? caption+': ' : '')+types(socket.connection)];
                            });
                            for (const field of spec?.fields || []) {
                                if (field.kind === 'choice')
                                    slots.push((field.label || field.id.replaceAll('-',' ')) + ': ' + field.choices.join(' / '));
                                if (field.kind === 'number')
                                    slots.push((field.label || field.id.replaceAll('-',' ')) + ': type a number');
                            }
                            const profileHats = registered.filter(hat);
                            const matching = !event && spec && profileHats.filter(source => spec.contexts.includes(source.children));
                            const warning = spec?.['context-warning'];
                            // A placement warning without an event name only makes sense on the canvas.
                            const limit = warning && !warning.endsWith(' does not work under this event.') ? warning : '';
                            const limits = limit || (matching?.length && matching.length < profileHats.length
                                ? 'Use under: ' + matching.map(source=>source.label).join('; ') + '.' : '');
                            const chips = event ? Object.entries(spec['event-values'] || {}).map(([key,label]) =>
                                label + ' (' + typeLabel(eventType(key) || 'Value') + ')').join(', ') : '';
                            const result = chips ? 'Chips: ' + chips : isSpawn(id) ? 'mob chip (Entity)' :
                                [callResult,procedureParameter].includes(id) || id==='get-variable' ? 'Depends on the value type' :
                                block.outputConnection ? types(block.outputConnection) : 'No value';
                            rows.push({id,category,label,help:block.getTooltip(),inputs:slots.join('; '),result,limits,
                                preview:referencePreview(block,workspace)});
                        } finally { block.dispose(false); }
                    }
                } finally {
                    B.Events.enable();
                    dispose();
                    mounts.delete(root);
                }
                collectReference(rows);
                return;
            }
            filterWorkspaceNoteMenu(B,workspace,notesEnabled && !readOnly);
            simplifyBlockMenu(B,workspace);
            if (addNote && !notesEnabled) addNote.hidden = true;
            if (notesEnabled && addNote && !readOnly) {
                host.addEventListener('input', event => {
                    const editable = event.target;
                    if (editable instanceof HTMLTextAreaElement && editable.classList.contains('blocklyCommentText')
                        && editable.value.length > 1000) editable.value = editable.value.slice(0,1000);
                });
                addNote.onclick = () => {
                    if (workspace.getTopComments().length >= workspaceNoteLimit) return;
                    const metrics = workspace.getMetrics();
                    const {scale} = workspace;
                    const note = B.serialization.workspaceComments.append({
                        x:(metrics.viewLeft + Math.max(40,metrics.viewWidth*0.62))/scale,
                        y:(metrics.viewTop + 44 + 22*(workspace.getTopComments().length % 5))/scale,
                        width:210,height:130
                    },workspace,{recordUndo:true});
                    B.getFocusManager()?.focusNode(note);
                };
            }
            host.classList.add('has-blockly');
            const toolbox = workspace.getToolbox();
            const searchPanel = root.querySelector('[data-rule-search]');
            if (searchPanel && toolbox) {
                const search = searchPanel.querySelector('input');
                toolbox.searchField = search;
                toolbox.searchStatus = searchPanel.querySelector('[aria-live]');
                toolbox.syncSearch = visible => {
                    searchPanel.hidden = !visible;
                    if (!visible) return;
                    const rail = toolbox.getWidth();
                    searchPanel.style.left = rail + 'px';
                    searchPanel.style.width = Math.min(Math.max(0,host.clientWidth - rail),toolbox.getFlyout().getWidth()) + 'px';
                };
                search.addEventListener('input', () => toolbox.searchBlocks(search.value));
                search.addEventListener('keydown', event => {
                    event.stopPropagation();
                    if (event.key === 'Enter') event.preventDefault();
                    if (event.key === 'Escape') {
                        event.preventDefault();
                        if (search.value) {
                            search.value = '';
                            toolbox.searchBlocks('');
                        } else {
                            const category = toolbox.getSelectedItem();
                            toolbox.clearSelection();
                            category?.getDiv()?.focus();
                        }
                    }
                });
                for (const eventName of ['pointerdown','mousedown','touchstart'])
                    searchPanel.addEventListener(eventName,event => event.stopPropagation());
            }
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
            // Start with the full script visible. Clicking a category opens the palette over it.
            if (undo) undo.onclick = () => {
                workspace.undo(false);
                sync();
            };

            const isProcedureValue = value => proceduresEnabled && value && typeof value==='object'
                && [callProcedure,procedureParameter].includes(value.kind);
            const authoredProcedures = new Map((lifetime.procedures || []).map(procedure=>[procedure.id,procedure]));
            const fromProcedureCall = (value,returns) => {
                const definition=authoredProcedures.get(value.procedure);
                const fields={TITLE:definition?.name || 'Missing My Block'};
                const parts=definition?.parts || [];
                const returnType=definition?.returnType || 'number';
                const inputs={};
                for (const part of parts) {
                    if (part.kind==='input' && Object.hasOwn(value.arguments || {},part.id))
                        inputs['SIG_'+part.id]=fromMessage(value.arguments[part.id]);
                }
                return {type:name(returns ? callResult : callProcedure),fields,inputs,extraState:{procedure:value.procedure,parts,returnType}};
            };
            const fromProcedureValue = value => {
                if (value.kind===callProcedure) return {block:fromProcedureCall(value,true)};
                for (const definition of authoredProcedures.values()) {
                    const part=definition.parts?.find(part=>part.kind==='input' && part.id===value.id);
                    if (part) return {block:{type:name(procedureParameter),fields:{TITLE:part.name},
                        extraState:{procedure:definition.id,parameter:part.id,valueType:part.type}}};
                }
                throw new Error('A saved parameter does not belong to a My Block.');
            };
            const fromPosition = value => {
                if (value.kind==='in-front') return {type:name('in-front'),inputs:{STEPS:numericSocket(value.steps,1),PLAYER:fromPlayer(value.player)}};
                if (isProcedureValue(value)) return fromProcedureValue(value).block;
                if (value.kind==='location-variable') return variableConnection('get-variable',value.name).block;
                if (value.kind==='npc-location') return {type:name('location-of'),inputs:{OBJECT:{block:{type:name(eventBlockId('npc'))}}}};
                if (value.kind==='location-of') {
                    const object=value.object;
                    if (isProcedureValue(object)) return {type:name('location-of'),inputs:{OBJECT:fromProcedureValue(object)}};
                    if (object.startsWith('variable:') || object.startsWith('spawn:')) return {type:name('location-of'),inputs:{OBJECT:fromMob(object)}};
                    const source = object==='player' ? 'current-player' : object==='owner' ? eventBlockId('player')
                        : object==='entry-mob' ? 'entry-mob' : ['entry-block','entry-item'].includes(object) ? 'reporter-'+object : eventBlockId(object);
                    return {type:name('location-of'),inputs:{OBJECT:object.startsWith('held-') ? fromItemObject(object) : {block:{type:name(source)}}}};
                }
                if (value.kind==='block-position') return {type:name('location-of'),inputs:{OBJECT:{block:fromBlockAt(value.position)}}};
                if (value.kind==='respawn-point') return {type:name('respawn-point')};
                if (value.kind==='coordinates') return {type:name('coordinates'),inputs:{X:fromCoordinate('X',value.x),Y:fromCoordinate('Y',value.y),Z:fromCoordinate('Z',value.z)}};
                if (value.kind==='safe-standing-spot') return {type:name('safe-standing-spot'),
                    inputs:{BASE:{block:fromPosition(value.base)},RADIUS:fromNumber(value.radius)}};
                if (value.kind==='offset') return {type:name('offset-position'),
                    inputs:{BASE:{block:fromPosition(value.base)},X:fromNumber(value.x),Y:fromNumber(value.y),Z:fromNumber(value.z)}};
                if (['from','to','location'].includes(value.kind)) return {type:name(eventBlockId(value.kind))};
                return {type:name('location-of'),inputs:{OBJECT:fromPlayer(value.kind==='owner')}};
            };
            // Old saves had implicit player sources. Show that source as a wired block.
            const fromPlayer = owner => isProcedureValue(owner) ? fromProcedureValue(owner)
                : (owner===true || owner==='owner') ? {block:{type:name(eventBlockId('player'))}}
                : {block:{type:name('current-player')}};
            const fromWorld = (owner,named,entry=false) => isProcedureValue(named) ? fromProcedureValue(named) : entry ? {block:{type:name('world-entry')}} : named
                ? {block:{type:name('world-named'),inputs:{NAME:fromText(named?.text ?? named)}}}
                : {block:{type:name('world-of-player'),inputs:{PLAYER:fromPlayer(owner)}}};
            const fromStringOperation = (id,value) => ({block:{
                type:name('string-'+id),
                inputs:Object.fromEntries(textOps[id][1].map(([key])=>[key,
                    textOpNumericInput(key) ? fromNumber(value[key]) : fromText(value[key])]))
            }});
            if (variablesEnabled && !readOnly) registerVariableButton();
            if (proceduresEnabled && !readOnly) workspace.registerButtonCallback('stem-procedure-make', () => variableAction(() => {
                if (definitions().length >= 6) throw new Error('Create at most 6 My Blocks.');
                nameProcedureDialog(null,(title,parts,returnType) => {
                    const procedure = self.crypto.randomUUID?.()
                        || Array.from(self.crypto.getRandomValues(new Uint32Array(4)),n=>n.toString(16)).join('-');
                    const metrics = workspace.getMetrics();
                    const block = B.serialization.blocks.append({type:name(defineProcedure),
                        x:(metrics.viewLeft+Math.min(260,metrics.viewWidth/2))/workspace.scale,
                        y:(metrics.viewTop+60)/workspace.scale,
                        fields:{TITLE:title},extraState:{procedure,parts,returnType}},workspace);
                    block.select();
                    refreshProcedures();
                });
            }));

            const fromNumber = value => {
                if (isProcedureValue(value)) return fromProcedureValue(value);
                if (typeof value==='number') return numberShadow(value);
                if (value.reporter==='variable') return variableConnection('get-variable',value.name);
                if (mobCountRange.has(value.reporter) || value.reporter === mobCountList)
                    return {block:{type:name('reporter-'+value.reporter),inputs:{
                        ...(value['mob-type'] != null ? {MOB_TYPE:fromText(value['mob-type'])} : {}),
                        ...(value.reporter === mobCountList ? {LIST:{block:fromPlayerList(value.list)}} :
                            {RADIUS:fromNumber(value.radius),POSITION:{block:fromPosition(value.position)}})}}};
                if (Object.hasOwn(textOps,value.reporter)) return fromStringOperation(value.reporter,value);
                if (value.reporter==='entry-count') return {block:{type:name('reporter-entry-count'),
                    inputs:{OBJECT:fromItemObject(value.object || 'entry-item')}}};
                if (value.reporter==='item-count') return {block:{type:name('item-count'),fields:{ITEM:value.material},inputs:{PLAYER:fromPlayer(value.player)}}};
                if (value.reporter==='world-time') return {block:{type:name('world-time'),inputs:{WORLD:fromWorld(value.player,value.world,value['world-entry'])}}};
                if (value.reporter==='slime-size') return {block:{type:name('slime-size'),inputs:{MOB:fromMob(value.subject)}}};
                if (value.reporter==='sqrt') return {block:{type:name('sqrt'),inputs:{NUMBER:fromNumber(value.value)}}};
                if (value.reporter==='round') return {block:{type:name('round-'+value.mode),inputs:{NUMBER:fromNumber(value.value)}}};
                if (value.reporter==='arithmetic') return {block:{type:name('arithmetic-'+value.operator),
                    inputs:{LEFT:fromNumber(value.left),RIGHT:fromNumber(value.right)}}};
                if (value.reporter==='random-integer') return {block:{type:name('random-integer'),
                    inputs:{LEFT:fromNumber(value.left),RIGHT:fromNumber(value.right)}}};
                if (value.reporter==='distance') return {block:{type:name('distance'),
                    inputs:{LEFT:{block:fromPosition(value.left)},RIGHT:{block:fromPosition(value.right)}}}};
                if (value.reporter==='coordinate') return {block:{type:name('coordinate-'+value.axis),
                    inputs:{POSITION:{block:fromPosition(value.position)}}}};
                if (['player-health','player-max-health','player-air','player-max-air','player-food','player-max-food'].includes(value.reporter))
                    return {block:{type:name('reporter-'+value.reporter),inputs:{PLAYER:fromPlayer(value.player)}}};
                return {block:{type:name(['damage','applied-damage'].includes(value.reporter) ? eventBlockId(value.reporter) : 'reporter-'+value.reporter)}};
            };
            const fromItemObject = source => {
                if (isProcedureValue(source)) return fromProcedureValue(source);
                const hit = /^held-(main|off)(-owner)?$/.exec(source);
                if (hit) return {block:{type:name('held-item-'+hit[1]),inputs:{PLAYER:fromPlayer(Boolean(hit[2]))}}};
                if (['tool','block'].includes(source)) return {block:{type:name(eventBlockId(source))}};
                if (source === 'legacy-entry') return {block:{type:name('legacy-loop-object')}};
                return {block:{type:name('reporter-'+source)}};
            };
            const fromBlockAt = position => ({type:name('block-at-location'),
                inputs:{LOCATION:{block:fromPosition(position)}}});
            const fromText = value => {
                if (isProcedureValue(value)) return fromProcedureValue(value);
                if (typeof value==='string') return shadowLiteral(value,'text');
                if (value['text-op']==='random-text-from-list') return {block:{type:name('random-text-from-list'),
                    inputs:{LIST:{block:fromPlayerList(value.list)}}}};
                if (value.kind==='block-at') {
                    const block = fromBlockAt(value.position);
                    if (value.property==='block-value') return {block};
                    if (value.property==='material-of' && value['direct-location'])
                        return {block:{type:name('reporter-entry-material'),inputs:{OBJECT:{block:fromPosition(value.position)}}}};
                    return {block:{type:name(value.property==='material-of' ? 'reporter-entry-material' : 'object-'+value.property),
                        inputs:{OBJECT:{block}}}};
                }
                if (['custom-mob-id','mob-tag'].includes(value.property)) return {block:{type:name(value.property),
                    inputs:{MOB:fromMob(value.kind)}}};
                if (value.property==='player-name') return {block:{type:name('player-name'),
                    inputs:{PLAYER:fromPlayer(value.kind)}}};
                if (value.kind==='npc' && value.property==='name') return {block:{type:name('npc-name'),
                    inputs:{NPC:{block:{type:name(eventBlockId('npc'))}}}}};
                if (value.property==='variable' || value.property==='variable-type')
                    return variableConnection(value.property==='variable' ? 'get-variable' : 'type-of-variable',value.kind);
                if (Object.hasOwn(textOps,value['text-op'])) return fromStringOperation(value['text-op'],value);
                if (value.property==='material-of') return {block:{type:name('reporter-entry-material'),
                    inputs:{OBJECT:fromItemObject(value.kind)}}};
                if (value.property==='event' && ['cause','reply'].includes(value.kind)) return {block:{type:name(eventBlockId(value.kind))}};
                if (['held-item','held-item-of-event-player'].includes(value.property)) return {block:{type:name('held-item-'+value.kind),
                    inputs:{PLAYER:fromPlayer(value.property==='held-item-of-event-player')}}};
                if (value.property.startsWith('entry-world:')) return {block:{type:name('world-'+value.property.slice(12)),
                    inputs:{WORLD:fromWorld(false,null,true)}}};
                if (value.property.startsWith('named-world:')) return {block:{type:name('world-'+value.property.slice(12)),
                    inputs:{WORLD:fromWorld(false,value.kind)}}};
                if (['world','world-of-event-player'].includes(value.property)) {
                    const owner=value.property==='world-of-event-player';
                    return value.kind==='biome' ? {block:{type:name('biome-at-player'),inputs:{PLAYER:fromPlayer(owner)}}}
                        : {block:{type:name('world-'+value.kind),inputs:{WORLD:fromWorld(owner)}}};
                }
                if (value.property==='player-team') return {block:{type:name('player-team-name'),inputs:{PLAYER:fromPlayer(value.kind)}}};
                if (value.property?.startsWith('round-team:')) return {block:{type:name('round-team-value'),
                    fields:{KEY:value.property.slice('round-team:'.length)},inputs:{PLAYER:fromPlayer(value.kind)}}};
                if (value.property?.startsWith('player-progress:')) return {block:{type:name('player-progress-value'),
                    fields:{KEY:value.property.slice('player-progress:'.length)},inputs:{PLAYER:fromPlayer(value.kind)}}};
                if (value.property?.startsWith('world-of-player:')) {
                    const key=value.property.split(':')[1];
                    return key==='biome' ? {block:{type:name('biome-at-player'),inputs:{PLAYER:fromPlayer(value.kind)}}}
                        : {block:{type:name('world-'+key),inputs:{WORLD:fromWorld(value.kind)}}};
                }
                if (isProcedureValue(value.kind)) return {block:{type:name('object-'+value.property),
                    inputs:{OBJECT:fromProcedureValue(value.kind)}}};
                return {block:{type:name('object-'+value.property),
                    inputs:{OBJECT:{block:{type:name(value.kind==='player' ? 'current-player' : eventBlockId(value.kind==='owner' ? 'player' : value.kind))}}}}};
            };
            const equalityBlock = (expr,isTyped) =>
                ['eq','ne'].includes(expr.relation) && [expr.left,expr.right].some(isTyped)
                    ? 'compare-'+expr.relation : expr.op+'-'+expr.relation;
            const fromExpr = expr => {
                if (isProcedureValue(expr)) return fromProcedureValue(expr).block;
                if (expr?.op === 'variable-is-unset') return variableConnection('variable-is-unset',expr.name).block;
                if (expr?.op === 'variable-truth') return variableConnection('get-variable',expr.name).block;
                if (expr?.op === 'boolean') return {type:name('boolean-value'),fields:{FLAG:String(expr.value)}};
                if (expr?.op === 'mob-exists') return {type:name('mob-exists'),inputs:{MOB_subject:fromMob(expr.subject)}};
                if (expr?.op === 'random-chance') return {type:name(expr.op),inputs:{PERCENT:fromNumber(expr.percent)}};
                if (expr?.op === 'has-respawn-point') return {type:name(expr.op)};
                if (expr?.op === 'text-in-list') return {type:name(expr.op),inputs:{
                    TEXT_SOURCE:fromText(expr.text),LIST:{block:fromPlayerList(expr.list)}}};
                if (['any-list-items-in','all-list-items-in'].includes(expr?.op)) return {type:name(expr.op),inputs:{
                    LEFT_LIST:{block:fromPlayerList(expr.left)},RIGHT_LIST:{block:fromPlayerList(expr.right)}}};
                if (expr?.op === 'has-effect') return {type:name(expr.op),inputs:{
                    PLAYER:fromPlayer(expr.player),EFFECT:fromEffectText(expr.effect,true)}};
                if (expr?.op === 'is-player-crouching') return {type:name(expr.op),inputs:{PLAYER:fromPlayer(expr.player)}};
                if (expr?.op === 'is-player-online') return {type:name(expr.op),inputs:{NAME:fromText(expr.name)}};
                if (expr?.op === 'has-item') return {type:name(expr.op),fields:{ITEM:expr.material},inputs:{PLAYER:fromPlayer(expr.player)}};
                if (expr?.op === 'text-equals') return {type:name('compare-'+(expr.relation || 'eq')),
                    inputs:{LEFT:fromText(expr.left),RIGHT:fromText(expr.right)}};
                if (['drop-location-clear','location-is-solid','can-player-stand'].includes(expr?.op)) return {type:name(expr.op),inputs:{LOCATION:{block:fromPosition(expr.position)}}};
                if (expr?.op === 'position-compare') return {type:name(equalityBlock(expr,
                    value=>value?.kind!=='location-variable' && !isProcedureValue(value))),
                    inputs:{LEFT:{block:fromPosition(expr.left)},RIGHT:{block:fromPosition(expr.right)}}};
                if (expr?.op === 'not') return {type:name(expr.op),inputs:{LEFT:{block:fromExpr(expr.left)}}};
                if (expr?.op === 'entity-kind') return {type:name('entity-kind-'+expr.value),
                    inputs:{ENTITY:isProcedureValue(expr.entity) ? fromProcedureValue(expr.entity) : {block:{type:name(eventBlockId(expr.entity.kind))}}}};
                if (expr?.op === 'number-compare') return {type:name(equalityBlock(expr,
                    value=>value?.reporter!=='variable' && !isProcedureValue(value))),inputs:{
                    LEFT:fromNumber(expr.left),RIGHT:fromNumber(expr.right)
                }};
                if (!['and','or','is','category'].includes(expr?.op))
                    throw new Error('An existing condition contains an unsupported operator.');
                return ['and','or'].includes(expr.op) ? {type:name(expr.op),inputs:{
                    LEFT:{block:fromExpr(expr.left)},RIGHT:{block:fromExpr(expr.right)}
                }} : {type:name(expr.op),inputs:{
                    SOURCE:{block:{type:name(['block','tool','event-block','event-tool'].includes(expr.source)
                        ? eventBlockId(expr.source.replace(/^event-/,'')) : 'reporter-'+expr.source),
                        ...(expr.source==='entry-material' ? {inputs:{OBJECT:fromItemObject('legacy-entry')}} : {})}},
                    VALUE:isProcedureValue(expr.value) ? fromProcedureValue(expr.value)
                        : shadowLiteral(expr.value,expr.op === 'category' ? 'category-value' : 'literal')
                }};
            };
            const fromPlayerList = value => {
                if (isProcedureValue(value)) return fromProcedureValue(value).block;
                if (value?.kind === 'variable') return variableConnection('get-variable',value.name).block;
                if (value?.kind==='player-effects') return {type:name(value.kind),inputs:{PLAYER:fromPlayer(value.player)}};
                if (value?.kind==='split-text') return {type:name(value.kind),inputs:{
                    TEXT_SOURCE:fromText(value.text),SEPARATOR:fromText(value.separator)}};
                if (['online-players','world-list','empty-list'].includes(value?.kind)) return {type:name(value.kind)};
                if (value?.kind === 'mobs-in-range') return {type:name('mobs-in-range'),inputs:{
                    RADIUS:value.radius && Object.hasOwn(value.radius,'text') ?
                        {...numberShadow(6),...fromText(value.radius.text)} : numericSocket(value.radius,6),
                    POSITION:{block:fromPosition(value.position)}}};
                if (value?.kind === 'event-list') return {type:name('event-list-'+value.name)};
                if (value?.kind === 'list') return {type:name('named-list'),fields:{NAME:value.name}};
                if (value?.kind === 'players-in-world') return {type:name(value.kind),inputs:{WORLD:fromWorld(value.player,value.world,value['world-entry'])}};
                const centre=fromPosition(value.position);
                return {type:name(value['exclude-owner'] ? 'other-players-in-range':'players-in-range'),
                    inputs:{RADIUS:numericSocket(value.radius,5),POSITION:{block:centre}}};
            };
            const fromMessage = value => {
                if (isProcedureValue(value)) return fromProcedureValue(value);
                if (typeof value === 'string') return shadowLiteral(value,'text');
                const body = value.value;
                switch (value.kind) {
                    case 'variable': return variableConnection('get-variable',value.name);
                    case 'variable-type': return variableConnection('type-of-variable',value.name);
                    case 'text': return fromText(body);
                    case 'number': return fromNumber(body);
                    case 'position': return {block:fromPosition(body)};
                    case 'mob-reference': return fromMob(body);
                    case 'item-reference': return fromItemObject(body);
                    case 'block-at': return {block:fromBlockAt(body)};
                    case 'world': return fromWorld(body.player,body.world,body['world-entry']);
                    case 'material': return typeof body==='string' ? shadowLiteral(body) : fromText(body);
                    case 'category': return shadowLiteral(body,'category-value');

                    case 'condition': return {block:fromExpr(body)};
                    case 'list-value': return {block:fromPlayerList(body)};
                    case 'object': return {block:{type:name(body.kind==='player' ? 'current-player' : eventBlockId(body.kind === 'owner' ? 'player' : body.kind))}};
                    case 'entry-material': return {block:{type:name('reporter-entry-material'),inputs:{OBJECT:fromItemObject('legacy-entry')}}};
                    case 'literal': return shadowLiteral(body,'literal');
                    default: throw new Error('This message contains an unsupported value.');
                }
            };
            const mobBlock = ref => ref==='entry-mob' ? 'entry-mob' : ref==='player' ? 'current-player'
                : eventBlockId(ref==='owner' ? 'player' : ref);
            const fromMob = ref => isProcedureValue(ref) ? fromProcedureValue(ref) : ref.startsWith('variable:') ? variableConnection('get-variable',ref.slice(9))
                : ref.startsWith('spawn:') ? {block:{type:name(eventBlockId('spawned-mob')),extraState:{result:ref.slice(6)}}}
                : {block:{type:name(mobBlock(ref))}};
            const fromList = (nodes,index=0,definition=null) => {
                const entry = nodes[index];
                const node = entry?.type==='say' && unifiesSay ? {...entry,type:'tell',recipients:{kind:'player'},'message-type':'info'} : entry;
                if (!node) return null;
                if (proceduresEnabled && node.type === callProcedure) {
                    const next = fromList(nodes,index+1,definition);
                    return {...fromProcedureCall(node,false),...(next ? {next:{block:next}} : {})};
                }
                if (proceduresEnabled && node.type === procedureReturn) {
                    return {type:name(procedureReturn),extraState:{valueType:definition?.returnType || 'number'},
                        inputs:{VALUE:fromMessage(node.value)}};
                }
                const spec = byId.get(node.type);
                if (!spec) throw new Error('An existing rule uses an unsupported block: ' + node.type + '.');
                const out = {type:name(node.type),fields:{},inputs:{}};
                const legacyAction = spec.fields.some(f=>f.kind==='action-message' && typeof node[f.id]==='string')
                    && !spec.fields.some(f=>['action-npc','action-player'].includes(f.kind) && node[f.id] !== undefined);
                for (const f of spec.fields) {
                    if (f.kind === 'action-npc') {
                        if (node[f.id]==='npc' || legacyAction) out.inputs['ACTION_'+f.id] = {block:{type:name(eventBlockId('npc'))}};
                    }
                    else if (f.kind === 'action-player') {
                        if (node[f.id] || legacyAction) out.inputs['ACTION_'+f.id] = fromPlayer(node[f.id] || 'owner');
                    }
                    else if (f.kind === 'action-message') {
                        if (node[f.id] != null) out.inputs['ACTION_'+f.id] = effectAction(node.type) && f.id === 'effect'
                            ? fromEffectText(node[f.id],node.type === 'effect')
                            : mobInputs[node.type]?.field === f.id ? fromMobType(node[f.id],node.type) : fromText(node[f.id]);
                    }
                    else if (effectAction(node.type) && effectNumbers.has(f.id)) out.inputs['EFFECT_'+f.id] = fromNumber(node[f.id] ?? f.initial);
                    else if (f.kind === 'variable-name') out.fields.VARIABLE = node[f.id];
                    else if (f.kind === 'variable-value') out.inputs.VARIABLE_VALUE = fromMessage(node[f.id]);
                    else if (f.kind === 'expression') out.inputs.TEST = {block:fromExpr(node[f.id])};
                    else if (f.kind === 'recipients') {
                        const audience=node[f.id];
                        out.inputs.RECIPIENTS = !audience || ['player','owner'].includes(audience.kind)
                            ? fromPlayer(audience?.kind==='owner')
                            : audience.kind==='online-players' ? {shadow:{type:name('say-all')}}
                            : audience.kind==='named-player' ? fromText(audience.name) : {block:fromPlayerList(audience)};
                    }
                    else if (f.kind === 'heal-target') out.inputs.PLAYER = node.type==='heal' && !itemUseEditor &&
                        typeof node[f.id]==='string' && !['current','owner'].includes(node[f.id]) ? fromMob(node[f.id]) : fromPlayer(node[f.id]);
                    else if (f.kind === 'player-list') out.inputs.LIST = {block:fromPlayerList(node[f.id])};
                    else if (f.kind === 'position') out.inputs.POSITION = {block:fromPosition(node[f.id])};
                    else if (f.kind === 'mutable-stack') out.inputs.STACK = fromItemObject(node[f.id] || 'entry-item');
                    else if (f.kind === 'mob-reference') out.inputs['MOB_'+f.id] = fromMob(node[f.id]);
                    else if (f.kind === 'mob-text') out.inputs['MOB_'+f.id] = fromText(node[f.id] ?? f.initial);
                    else if (f.kind === 'mob-equipment') out.inputs.MOB_equipment = typeof node[f.id]==='string' && node[f.id].startsWith('new:')
                        ? shadowLiteral(node[f.id].slice(4)) : fromItemObject(node[f.id]);
                    else if (f.kind === 'entity') out.inputs.ENTITY = isProcedureValue(node[f.id]) ? fromProcedureValue(node[f.id]) : {block:{type:name(eventBlockId(node[f.id].kind))}};
                    else if (f.kind === 'number-value') out.inputs.NUMBER = fromNumber(node[f.id]);
                    else if (f.kind === 'say-value') out.inputs.MESSAGE = fromMessage(node[f.id]);
                    else if (f.kind === 'text-value') out.inputs.MESSAGE = shadowLiteral(node[f.id],'text');
                    else if (f.kind !== 'event-player') out.fields[f.id] = node[f.id] ?? f.initial;
                }
                if (node.type==='tell' && unifiesSay) out.fields['message-type']=node['message-type'] || 'info';
                if (node.children?.length) out.inputs.DO = {block:fromList(node.children,0,definition)};
                if (spec['else-socket'] && node.otherwise?.length) out.inputs.ELSE = {block:fromList(node.otherwise,0,definition)};
                if (isSpawn(node.type) && node.result) out.extraState={result:node.result};
                if (node['legacy-cap'] != null) out.extraState = {legacyCap:node['legacy-cap']};
                const next = hat(spec) ? null : fromList(nodes,index+1,definition);
                if (next) out.next = {block:next};
                return out;
            };

            const idOf = type => exactBlockIds.get(type) || '';
            // Only this profile's registered Blockly types can be restored. On disk use
            // their stable IDs, never the Blockly names generated for a particular tab.
            const draftState = (data, restore = false) => {
                const oldSay = restore && data.type==='say' && unifiesSay;
                const id = oldSay ? 'tell' : restore ? data.type : idOf(data.type);
                const type = restore ? registeredDraftTypes.get(id) : id;
                if (!type) throw new Error('A draft block is not available in this editor.');
                const out = {type};
                for (const key of ['fields','extraState']) if (Object.hasOwn(data,key)) out[key] = data[key];
                const connection = slot => Object.fromEntries(['block','shadow'].filter(key => slot[key])
                    .map(key => [key,draftState(slot[key],restore)]));
                if (data.inputs) out.inputs = Object.fromEntries(Object.entries(data.inputs)
                    .map(([key,slot]) => [key,connection(slot)]));
                if (restore && id === 'repeat-times' && Number.isFinite(out.fields?.times)) {
                    const {times,...otherFields} = out.fields;
                    out.inputs ??= {};
                    out.inputs.NUMBER ??= numberShadow(times);
                    out.fields = otherFields;
                }
                if (restore && id === 'world-named' && typeof out.fields?.NAME === 'string') {
                    const {NAME,...fields} = out.fields;
                    out.inputs ??= {};
                    out.inputs.NAME ??= shadowLiteral(NAME,'text');
                    out.fields=fields;
                }
                if (restore && id === 'coordinates' && out.fields) {
                    const fields={...out.fields};
                    for (const axis of ['X','Y','Z']) if (Number.isFinite(fields[axis])) {
                        out.inputs ??= {};
                        out.inputs[axis] ??= coordinateShadow(axis,fields[axis]);
                        delete fields[axis];
                    }
                    out.fields=fields;
                }
                if (restore && id === 'scale-mob' && Number.isFinite(out.fields?.scale)) {
                    const {scale,...fields} = out.fields;
                    out.inputs ??= {};
                    out.inputs.NUMBER ??= numberShadow(scale);
                    out.fields=fields;
                }
                const oldNumber = ({'in-front':'STEPS','mobs-in-range':'RADIUS','players-in-range':'RADIUS','other-players-in-range':'RADIUS'})[id];
                if (restore && oldNumber && Number.isFinite(out.fields?.[oldNumber])) {
                    const {[oldNumber]:number,...otherFields} = out.fields;
                    out.inputs ??= {};
                    out.inputs[oldNumber] ??= numberShadow(number);
                    out.fields = otherFields;
                }
                if (restore && mobInputs[id]) {
                    const {field,picker} = mobInputs[id];
                    const socket = 'ACTION_'+field;
                    const saved = data.inputs?.[socket]?.shadow;
                    const legacyValue = out.fields?.[field];
                    out.inputs ??= {};
                    if (!out.inputs[socket] && typeof legacyValue === 'string')
                        out.inputs[socket] = fromMobType(legacyValue,id);
                    else if (saved && ['text','literal',picker].includes(saved.type)) {
                        const value = saved.type === picker ? saved.fields?.MOB : saved.fields?.TEXT;
                        if (typeof value === 'string') {
                            const restored = fromMobType(value,id);
                            const connected = out.inputs[socket]?.block;
                            out.inputs[socket] = connected ? {...restored,block:connected} : restored;
                        }
                    }
                    out.inputs[socket] ??= {shadow:mobShadow(id)};
                    if (Object.hasOwn(out.fields ?? {},field)) {
                        const {[field]:unused,...rest} = out.fields;
                        out.fields = rest;
                    }
                }
                if (restore && effectAction(id) && out.fields) {
                    const fields={...out.fields};
                    for (const key of effectNumbers) if (Number.isFinite(fields[key])) {
                        out.inputs ??= {};
                        out.inputs['EFFECT_'+key] ??= numberShadow(fields[key]);
                        delete fields[key];
                    }
                    out.fields=fields;
                }
                if (oldSay) {
                    out.inputs ??= {};
                    out.inputs.RECIPIENTS = fromPlayer(false);
                    out.fields = {...out.fields,'message-type':'info'};
                }
                if (data.next) out.next = connection(data.next);
                return out;
            };
            const coordinates = block => {
                const {x,y} = block.getRelativeToSurfaceXY();
                return {x:Math.round(x),y:Math.round(y)};
            };
            const eventStackKey = (counts,id) => {
                const index = counts.get(id) || 0;
                counts.set(id,index+1);
                return 'event:'+id+':'+index;
            };
            const linked = (block,key) => block.getInputTargetBlock(key);
            const readProcedureArgs = (block,definition) => {
                const entries=(definition.stemParts || []).filter(part=>part.kind==='input').map(part=>{
                    const child=linked(block,'SIG_'+part.id);
                    if (!child) throw new Error('Connect a value for '+part.name+' on '+definition.getFieldValue('TITLE')+'.');
                    return [part.id,toTypedOperand(child,part.type)];
                });
                return entries.length ? {arguments:Object.fromEntries(entries)} : {};
            };
            const procedureValue = (block,use) => {
                if (!proceduresEnabled || !block) return null;
                const kind=idOf(block.type);
                let marker;
                if (kind===procedureParameter) {
                    if (enclosingDefinition(block)?.stemProcedure!==block.stemProcedure
                        || !definitionFor(block.stemProcedure)?.stemParts?.some(part=>part.id===block.stemParameter))
                        throw new Error('Use this input inside its own My Block definition.');
                    marker={kind,id:block.stemParameter};
                } else if (kind===callResult) {
                    const definition=definitionFor(block.stemProcedure);
                    if (!definition || !hasReturn(definition))
                        throw new Error('This call needs a definition with a Return.');
                    marker={kind:callProcedure,procedure:block.stemProcedure,...readProcedureArgs(block,definition)};
                } else return null;
                return use ? {...marker,use} : marker;
            };
            const toTypedOperand = (block,type) => {
                if (!block) throw new Error('Connect a '+functionTypes[type][0].toLowerCase()+' value.');
                const marker=procedureValue(block);
                if (marker) return marker;
                const value=({number:()=>['number',toNumber(block)],text:()=>['text',toText(block)],
                    boolean:()=>['condition',toExpr(block)],location:()=>['position',toPosition(block)],
                    list:()=>['list-value',toPlayerList(block)],player:()=>['object',{kind:toPlayer(block)}],
                    mob:()=>['mob-reference',toMob(block)],entity:()=>['mob-reference',toMob(block)],
                    block:()=>idOf(block.type)==='block-at-location' ? ['block-at',toPosition(linked(block,'LOCATION'))]
                        : ['item-reference',toItemObject(block)],item:()=>['item-reference',toItemObject(block,true)],
                    world:()=>['world',toWorld(block)],
                    material:()=>['material',idOf(block.type)==='literal' ? block.getFieldValue('TEXT') : toText(block)],category:()=>['category',block.getFieldValue('TEXT')]})[type]();
                return {kind:value[0],value:value[1]};
            };
            const toPosition = (block,depth=1) => {
                const reference=procedureValue(block,'position');
                if (reference) return reference;
                if (!block || depth>4) throw new Error('Connect a position with at most three offsets.');
                const type=idOf(block.type);
                const coords=()=>Object.fromEntries(['x','y','z'].map(axis=>[axis,toNumber(linked(block,axis.toUpperCase()))]));
                if (type==='respawn-point') return {kind:'respawn-point'};
                if (type==='coordinates') return {kind:'coordinates',...coords()};
                if (type==='in-front') return {kind:'in-front',player:toPlayer(linked(block,'PLAYER')),steps:toNumber(linked(block,'STEPS'))};
                if (type==='safe-standing-spot') return {kind:'safe-standing-spot',base:toPosition(linked(block,'BASE'),depth+1),
                    radius:toNumber(linked(block,'RADIUS'))};
                if (type==='offset-position') return {kind:'offset',base:toPosition(linked(block,'BASE'),depth+1),
                    x:toNumber(linked(block,'X')),y:toNumber(linked(block,'Y')),z:toNumber(linked(block,'Z'))};
                if (type==='get-variable') return {kind:'location-variable',name:variableFrom(block)};
                if (type==='location-of') {
                    const objectReference=procedureValue(linked(block,'OBJECT'),'object');
                    if (objectReference) return {kind:'location-of',object:objectReference};
                    const source=idOf(linked(block,'OBJECT')?.type || '');
                    if (source==='block-at-location') return {kind:'block-position',
                        position:toPosition(linked(linked(block,'OBJECT'),'LOCATION'),depth+1)};
                    if (source==='event-value-spawned-mob') return {kind:'location-of',object:toMob(linked(block,'OBJECT'))};
                    if (source==='get-variable') return {kind:'location-of',object:'variable:'+variableFrom(linked(block,'OBJECT'))};
                    const object=({'current-player':'player','event-value-player':'owner',
                        'event-value-npc':'npc','event-value-mob':'mob','event-value-damager':'damager',
                        'event-value-target':'target','event-value-spawned-mob':'spawned-mob','entry-mob':'entry-mob',
                        'event-value-block':'block','event-value-tool':'tool',
                        'reporter-entry-block':'entry-block','reporter-entry-item':'entry-item'})[source] ||
                        (['held-item-main','held-item-off'].includes(source) ? toItemObject(linked(block,'OBJECT'),true) : null);
                    if (!object) throw new Error('Connect a player, block, item, mob or NPC.');
                    return {kind:'location-of',object};
                }
                if (['event-value-from','event-value-to','event-value-location'].includes(type)) return {kind:type.slice('event-value-'.length)};
                throw new Error('Connect a position.');
            };
            const toMob = block => {
                const reference=procedureValue(block,'mob');
                if (reference) return reference;
                const id=idOf(block?.type || '');
                if (id==='get-variable') return 'variable:'+variableFrom(block);
                if (id==='event-value-spawned-mob' && block.stemSpawnResult) return 'spawn:'+block.stemSpawnResult;
                if (id==='entry-mob') return id;
                if (id==='current-player') return 'player';
                if (id==='event-value-player') return 'owner';
                if (['mob','target','damager','spawned-mob'].some(ref=>eventBlockId(ref)===id)) return id.slice('event-value-'.length);
                throw new Error('Connect a player or mob chip.');
            };
            const toEntity = block => {
                const reference=procedureValue(block,'entity');
                if (reference) return reference;
                if (idOf(block?.type || '') !== 'event-value-damager') throw new Error('Connect an entity, such as Damager.');
                return {kind:'damager'};
            };
            const itemId = b => {
                const material=b.getFieldValue('ITEM').trim().toLowerCase().replace(/^minecraft:/,'');
                if (!/^(?:[a-z0-9_]{1,64}|stemcraft:[a-z0-9_][a-z0-9_-]{0,63})$/.test(material)) throw new Error('Use a item ID such as apple or stemcraft:apple_pie.');
                return material;
            };
            const toNpc = block => {
                if (idOf(block?.type || '')!==eventBlockId('npc')) throw new Error('Connect an NPC.');
                return 'npc';
            };
            const toPlayer = block => {
                const reference=procedureValue(block,'player');
                if (reference) return reference;
                const id=idOf(block?.type || '');
                if (id==='current-player') return 'player';
                if (id===eventBlockId('player')) return 'owner';
                throw new Error('Connect a player.');
            };
            const toWorld = block => {
                const reference=procedureValue(block,'world');
                if (reference) return {world:reference};
                const id=idOf(block?.type || '');
                if (id==='world-of-player') return {player:toPlayer(linked(block,'PLAYER'))};
                if (id==='world-entry') return {'world-entry':true};
                if (id==='world-named') {
                    const value=toText(linked(block,'NAME'));
                    if (typeof value !== 'string') return {world:{text:value}};
                    const world=value.trim();
                    if (!/^[a-zA-Z0-9_.:/-]{1,100}$/.test(world)) throw new Error('Enter a loaded world name or ID.');
                    return {world};
                }
                throw new Error('Connect a world.');
            };
            const toStringOperation = (id,b,depth) => {
                if (depth > 7) throw new Error('Use at most seven nested text and maths blocks.');
                const [output,inputs]=textOps[id];
                return {[output==='StemcraftNumber' ? 'reporter' : 'text-op']:id,
                    ...Object.fromEntries(inputs.map(([key])=>[key,textOpNumericInput(key)
                        ? toNumber(linked(b,key),depth+1) : toText(linked(b,key),depth+1)]))};
            };
            const toItemObject = (block,itemOnly=false) => {
                const reference=procedureValue(block,itemOnly ? 'item' : 'object');
                if (reference) return reference;
                const id=idOf(block?.type || '');
                if (id === 'event-value-tool') return 'tool';
                if (id === 'event-value-block' && !itemOnly) return 'block';
                if (id === 'reporter-entry-item') return 'entry-item';
                if (id === 'reporter-entry-block' && !itemOnly) return 'entry-block';
                if (id === 'legacy-loop-object' && !itemOnly) return 'legacy-entry';
                if (['held-item-main','held-item-off'].includes(id)) {
                    const player=toPlayer(linked(block,'PLAYER'));
                    if (isProcedureValue(player)) throw new Error('Use the event player to get a held item here.');
                    return 'held-'+id.slice(10)+(player==='owner' ? '-owner' : '');
                }
                throw new Error(itemOnly ? 'Connect an item stack.' : 'Connect a block or item stack.');
            };
            const toNumber = (b,depth=1) => {
                const reference=procedureValue(b,'number');
                if (reference) return reference;
                if (depth>7) throw new Error('Use at most seven nested maths blocks.');
                const kind=idOf(b?.type || '');
                if (kind==='number' || /^coordinate-number-[xyz]$/.test(kind)) return b.getFieldValue('NUMBER');
                if (kind==='get-variable') return {reporter:'variable',name:variableFrom(b)};
                if (kind.startsWith('string-') && Object.hasOwn(textOps,kind.slice(7)))
                    return toStringOperation(kind.slice(7),b,depth);
                if (kind==='world-time') return {reporter:kind,...toWorld(linked(b,'WORLD'))};
                if (kind==='item-count') return {reporter:kind,material:itemId(b),player:toPlayer(linked(b,'PLAYER'))};
                if (kind==='slime-size') return {reporter:kind,subject:toMob(linked(b,'MOB'))};
                if (kind==='sqrt') return {reporter:'sqrt',value:toNumber(linked(b,'NUMBER'),depth+1)};
                if (kind.startsWith('round-')) return {reporter:'round',mode:kind.slice(6),value:toNumber(linked(b,'NUMBER'),depth+1)};
                if (kind.startsWith('arithmetic-')) return {reporter:'arithmetic',operator:kind.slice(11),
                    left:toNumber(linked(b,'LEFT'),depth+1),right:toNumber(linked(b,'RIGHT'),depth+1)};
                if (kind==='random-integer') return {reporter:kind,
                    left:toNumber(linked(b,'LEFT'),depth+1),right:toNumber(linked(b,'RIGHT'),depth+1)};
                if (kind==='distance') return {reporter:kind,left:toPosition(linked(b,'LEFT')),right:toPosition(linked(b,'RIGHT'))};
                if (kind.startsWith('coordinate-')) return {reporter:'coordinate',axis:kind.slice(11),position:toPosition(linked(b,'POSITION'))};
                if (['event-value-damage','event-value-applied-damage'].includes(kind))
                    return {reporter:kind.slice('event-value-'.length)};
                const reporter=kind.replace(/^reporter-/, '');
                if (reporter === mobCountList)
                    return {reporter,'mob-type':toText(linked(b,'MOB_TYPE'),depth+1),list:toPlayerList(linked(b,'LIST'))};
                if (mobCountRange.has(reporter))
                    return {reporter,...(reporter === 'mob-type-count-in-range' ? {'mob-type':toText(linked(b,'MOB_TYPE'),depth+1)} : {}),
                        radius:toNumber(linked(b,'RADIUS'),depth+1),position:toPosition(linked(b,'POSITION'))};
                if (reporter==='entry-count') return {reporter,object:toItemObject(linked(b,'OBJECT'),true)};
                if (['player-health','player-max-health','player-air','player-max-air','player-food','player-max-food'].includes(reporter)) return {reporter,player:toPlayer(linked(b,'PLAYER'))};
                if (reporters.get(reporter)?.kind==='number') return {reporter};
                throw new Error('Connect a number or a value such as Damage.');
            };
            const blockAtText = (block,property) => ({property,kind:'block-at',position:toPosition(linked(block,'LOCATION'))});
            const toText = (block,depth=1) => {
                const reference=procedureValue(block,'text');
                if (reference) return reference;
                if (depth > 7) throw new Error('Use at most seven nested text and maths blocks.');
                const id=idOf(block?.type || '');
                if (id==='random-text-from-list') return {'text-op':id,list:toPlayerList(linked(block,'LIST'),depth+1)};
                if (id.startsWith('string-') && Object.hasOwn(textOps,id.slice(7)))
                    return toStringOperation(id.slice(7),block,depth);
                if (id==='status-effect-choice' || id==='shared-effect-choice') return block.getFieldValue('EFFECT');
                if (id==='vanilla-mob-choice' || id==='custom-mob-choice') return block.getFieldValue('MOB');
                if (id==='text') return block.getFieldValue('TEXT');
                if (id==='player-name') return {property:'player-name',kind:toPlayer(linked(block,'PLAYER'))};
                if (id==='player-team-name') return {property:'player-team',kind:toPlayer(linked(block,'PLAYER'))};
                if (id==='player-progress-value' || id==='round-team-value') {
                    const key=block.getFieldValue('KEY').trim();
                    if (!/^[a-z][a-z0-9_-]{0,23}:[a-z][a-z0-9_/-]{0,39}$/.test(key)) throw new Error('Use a namespaced key like museum:tour.');
                    return {property:(id==='round-team-value' ? 'round-team:' : 'player-progress:')+key,kind:toPlayer(linked(block,'PLAYER'))};
                }
                if (id==='get-variable' || id==='type-of-variable')
                    return {property:id==='get-variable' ? 'variable':'variable-type',kind:variableFrom(block)};
                if (['custom-mob-id','mob-tag'].includes(id)) return {property:id,kind:toMob(linked(block,'MOB'))};
                if (id==='npc-name') return {property:'name',kind:toNpc(linked(block,'NPC'))};
                if (id==='reporter-entry-material') {
                    const object = linked(block,'OBJECT');
                    if (idOf(object?.type || '') === 'block-at-location') return blockAtText(object,'material-of');
                    if (object?.outputConnection?.getCheck()?.includes('StemcraftPosition'))
                        return {property:'material-of',kind:'block-at',position:toPosition(object),'direct-location':true};
                    return {property:'material-of',kind:toItemObject(object)};
                }
                if (['event-value-cause','event-value-reply'].includes(id)) return {property:'event',kind:id.slice(12)};
                if (['held-item-main','held-item-off'].includes(id)) {
                    const player=toPlayer(linked(block,'PLAYER'));
                    if (isProcedureValue(player)) throw new Error('Use the event player to get a held item here.');
                    return {property:player==='owner' ? 'held-item-of-event-player':'held-item',kind:id.slice(10)};
                }
                if (id==='biome-at-player') {
                    const player=toPlayer(linked(block,'PLAYER'));
                    return isProcedureValue(player) ? {property:'world-of-player:biome',kind:player}
                        : {property:player==='owner' ? 'world-of-event-player':'world',kind:'biome'};
                }
                if (['world-name','world-dimension','world-weather'].includes(id)) {
                    const source=toWorld(linked(block,'WORLD'));
                    const kind=id.slice(6);
                    return source['world-entry'] ? {property:'entry-world:'+kind,kind:'world'}
                        : source.world ? {property:'named-world:'+kind,kind:source.world}
                        : isProcedureValue(source.player) ? {property:'world-of-player:'+kind,kind:source.player}
                        : {property:source.player==='owner'?'world-of-event-player':'world',kind};
                }
                if (id==='object-name' || id==='object-type') {
                    const reference=procedureValue(linked(block,'OBJECT'),'object');
                    if (reference) return {property:id.slice(7),kind:reference};
                    const source=idOf(linked(block,'OBJECT')?.type || '');
                    if (source==='block-at-location') return blockAtText(linked(block,'OBJECT'),id.slice(7));
                    const kind=({'event-value-block':'block','event-value-tool':'tool','current-player':'player',
                        'event-value-player':'owner','event-value-mob':'mob','event-value-damager':'damager'})[source];
                    if (kind) return {property:id.slice(7),kind};
                    throw new Error('Connect a block, item, player or mob to '+id.slice(7)+' of.');
                }
                throw new Error('Connect text, a name or a type to both sides of the text comparison.');
            };
            const toExpr = (block,depth=1) => {
                const reference=procedureValue(block,'condition');
                if (reference) return reference;
                if (!block) throw new Error('Snap a comparison into each open logic socket.');
                if (depth > 7) throw new Error('There are too many nested logic blocks.');
                const op = idOf(block.type);
                if (op === 'get-variable') return {op:'variable-truth',name:variableFrom(block)};
                if (op === 'variable-is-unset') return {op,name:variableFrom(block)};
                if (op === 'boolean-value') return {op:'boolean',value:block.getFieldValue('FLAG')==='true'};
                if (op === 'mob-exists') return {op,subject:toMob(linked(block,'MOB_subject'))};
                if (op === 'random-chance') return {op,percent:toNumber(linked(block,'PERCENT'))};
                if (op === 'has-respawn-point') return {op};
                if (op === 'text-in-list') return {op,text:toText(linked(block,'TEXT_SOURCE')),list:toPlayerList(linked(block,'LIST'))};
                if (['any-list-items-in','all-list-items-in'].includes(op)) return {op,
                    left:toPlayerList(linked(block,'LEFT_LIST')),right:toPlayerList(linked(block,'RIGHT_LIST'))};
                if (op === 'has-effect') return {op,player:toPlayer(linked(block,'PLAYER')),effect:toText(linked(block,'EFFECT'))};
                if (op === 'is-player-crouching') return {op,player:toPlayer(linked(block,'PLAYER'))};
                if (op === 'is-player-online') return {op,name:toText(linked(block,'NAME'))};
                if (op === 'has-item') return {op,material:itemId(block),player:toPlayer(linked(block,'PLAYER'))};
                if (op === 'and' || op === 'or') return {op,
                    left:toExpr(linked(block,'LEFT'),depth+1),right:toExpr(linked(block,'RIGHT'),depth+1)};
                if (op === 'not') return {op,left:toExpr(linked(block,'LEFT'),depth+1)};
                if (['drop-location-clear','location-is-solid','can-player-stand'].includes(op)) return {op,position:toPosition(linked(block,'LOCATION'))};
                if (op.startsWith('position-compare-')) return {op:'position-compare',relation:op.slice(17),
                    left:toPosition(linked(block,'LEFT')),right:toPosition(linked(block,'RIGHT'))};
                if (op.startsWith('compare-')) {
                    const left=linked(block,'LEFT'), right=linked(block,'RIGHT');
                    if (!left || !right) throw new Error('Connect a value to both sides of the comparison.');
                    const options = value => (value.outputConnection?.getCheck() || Object.keys(comparisonTypes))
                        .map(type=>comparisonTypes[type]).filter(Boolean);
                    const common = options(left).filter(type=>options(right).includes(type));
                    if (!common.length) throw new Error('Compare two numbers, two pieces of text or two locations.');
                    const relation=op.slice(8);
                    // A typed operand selects the right comparison. If both are
                    // untyped, retain the existing variable-to-text behaviour.
                    const type=common.includes('text') ? 'text' : common[0];
                    if (type==='number') return {op:'number-compare',relation,left:toNumber(left),right:toNumber(right)};
                    if (type==='position') return {op:'position-compare',relation,left:toPosition(left),right:toPosition(right)};
                    return {op:'text-equals',relation,left:toText(left),right:toText(right)};
                }
                if (op.startsWith('text-equals-')) return {op:'text-equals',relation:op.slice(12),
                    left:toText(linked(block,'LEFT')),right:toText(linked(block,'RIGHT'))};
                if (op.startsWith('entity-kind-')) return {op:'entity-kind',entity:toEntity(linked(block,'ENTITY')),value:op.slice(12)};
                if (op.startsWith('number-compare-')) return {op:'number-compare',relation:op.slice(15),
                    left:toNumber(linked(block,'LEFT')),right:toNumber(linked(block,'RIGHT'))};
                if (op !== 'is' && op !== 'category') throw new Error('Use a comparison in this logic socket.');
                const sourceType=idOf(linked(block,'SOURCE')?.type || '');
                const source=['event-value-block','event-value-tool'].includes(sourceType)
                    ? sourceType.replace('event-value-','event-') : sourceType.replace(/^reporter-/,'');
                if (source==='entry-material' && toItemObject(linked(linked(block,'SOURCE'),'OBJECT'))!=='legacy-entry')
                    throw new Error('Use a text comparison with Material of and a Minecraft ID.');
                const literal = linked(block,'VALUE');
                const right=procedureValue(literal,op==='category' ? 'category' : 'material');
                if (right && (['event-block','event-tool'].includes(source) || reporters.has(source)))
                    return {op,source,value:right};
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
            const toPlayerList = (block,depth=1) => {
                const reference=procedureValue(block,'list');
                if (reference) return reference;
                const kind = idOf(block?.type || '');
                if (kind==='player-effects') return {kind,player:toPlayer(linked(block,'PLAYER'))};
                if (kind==='split-text') return {kind,text:toText(linked(block,'TEXT_SOURCE'),depth+1),
                    separator:toText(linked(block,'SEPARATOR'),depth+1)};
                if (kind==='say-all') return {kind:'online-players'};
                if (['online-players','world-list','empty-list'].includes(kind)) return {kind};
                if (kind==='get-variable') return {kind:'variable',name:variableFrom(block)};
                if (kind.startsWith('event-list-')) return {kind:'event-list',name:kind.slice('event-list-'.length)};
                if (kind === 'named-list') return {kind:'list',name:listName(block.getFieldValue('NAME'))};
                if (kind==='mobs-in-range') {
                    const input=linked(block,'RADIUS'), checks=input?.outputConnection?.getCheck() || [];
                    const radius=checks.includes('StemcraftText') && !checks.includes('StemcraftNumber')
                        ? {text:toText(input,depth+1)} : toNumber(input,depth+1);
                    return {kind,radius,position:toPosition(linked(block,'POSITION'))};
                }
                if (kind==='players-in-world') return {kind,...toWorld(linked(block,'WORLD'))};
                if (!['players-in-range','other-players-in-range'].includes(kind)) throw new Error('Connect a list.');
                const position=toPosition(linked(block,'POSITION'));
                return {kind:'players-in-range',radius:toNumber(linked(block,'RADIUS'),depth+1),'exclude-owner':kind==='other-players-in-range',position};
            };
            const toMessage = block => {
                const reference=procedureValue(block,undefined);
                if (reference) return reference;
                const id=idOf(block?.type || '');
                const checks=block?.outputConnection?.getCheck() || [];
                const typed=(kind,value)=>({kind,value});
                if (!block) throw new Error('Type a message or connect a value to say.');
                if (id==='get-variable' || id==='type-of-variable')
                    return {kind:id==='get-variable' ? 'variable':'variable-type',name:variableFrom(block)};
                if (id==='text') {
                    const text=toText(block);
                    if (text.trim()) return text;
                    if (block.outputConnection?.targetBlock()?.getField('VARIABLE')) return typed('text',text);
                    throw new Error('Type a message or connect a value to say.');
                }
                if (id==='category-value' || id==='literal') {
                    const text=block.getFieldValue('TEXT').trim();
                    if (!text || text.length>80) throw new Error('Use a short Minecraft ID or category.');
                    return typed(id==='category-value' ? 'category':'literal',text);
                }
                if (id==='block-at-location') return typed('text',blockAtText(block,'block-value'));
                if (id==='reporter-entry-block') return typed('text',{property:'material-of',kind:'entry-block'});
                if (id==='reporter-entry-material')
                    return idOf(linked(block,'OBJECT')?.type || '') === 'legacy-loop-object' ? typed('entry-material',true) : typed('text',toText(block));
                const objects={'event-value-block':'block','event-value-tool':'tool','current-player':'player',
                    'event-value-player':rootType === 'active-for' ? 'owner' : 'player','event-value-damager':'damager'};
                if (['entry-mob','event-value-mob','event-value-target','event-value-spawned-mob'].includes(id)) return typed('mob-reference',toMob(block));
                if (Object.hasOwn(objects,id)) return typed('object',{kind:objects[id],property:'name'});
                if (checks.includes('StemcraftText')) return typed('text',toText(block));
                if (checks.includes('StemcraftNumber')) return typed('number',toNumber(block));
                if (checks.includes('StemcraftPosition')) return typed('position',toPosition(block));
                if (checks.includes('StemcraftList')) return typed('list-value',toPlayerList(block));
                if (checks.includes('Boolean')) return typed('condition',toExpr(block));
                throw new Error('Connect a value to say.');
            };
            // Blockly already points a warning icon's hover tooltip at its block.
            // Swap in the current diagnostics while retaining the original help text.
            const helpTooltips = new WeakMap();
            const refreshWarningTooltip = block => {
                const message = [block.stemDraftWarning,block.stemContextWarning].filter(Boolean).join('\n');
                if (message) {
                    if (!helpTooltips.has(block)) helpTooltips.set(block,block.tooltip);
                    block.setTooltip(message);
                } else if (helpTooltips.has(block)) {
                    block.setTooltip(helpTooltips.get(block));
                    helpTooltips.delete(block);
                }
            };
            const sync = () => {
                let count = 1;
                const warnings = [];
                const warnBlock = (block,message) => {
                    if (block.stemContextWarning !== message) {
                        block.stemContextWarning = message;
                        block.setWarningText(message,'stemcraft-context');
                        refreshWarningTooltip(block);
                    }
                };
                const markValues = (block,context,entry,events) => {
                    if (!block) return;
                    const id=idOf(block.type);
                    const reporter=reporters.get(id.replace(/^reporter-/, ''));
                    const carried=id.match(/^event-(?:value|list)-(.+)$/);
                    const unavailable=carried && carried[1]!=='spawned-mob' && !Object.hasOwn(events,carried[1]);
                    const spawnMissing = id==='event-value-spawned-mob' && block.stemSpawnResult
                        && !Object.hasOwn(events,'spawn:'+block.stemSpawnResult);
                    const mismatch = reporter?.['entry-types'] && entry !== 'unknown' && !reporter['entry-types'].includes(entry)
                        && (reporter['entry-types'][0] !== 'player' || (entry && entry !== 'unknown'));
                    const message = spawnMissing ? 'Put this chip after the spawn block it came from in the same event.' : id==='entry-mob' && !['mob','unknown'].includes(entry) ? 'Use this chip inside a loop over mobs.' : id === 'world-entry' && !['world','unknown'].includes(entry) ? 'Use this world inside a loop over worlds.'
                        : unavailable ? 'This chip needs an event with the same value.' : mismatch ? (reporter.warning || 'Player health needs a player, not a block or item.')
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
                            ? 'Put this block under an event.' : (spec['context-warning'] || 'This block is not available under this event.'))
                            : (ancestors.includes(spec.id) && spec['nested-warning'] || null);
                        if (['scale-entry-count','set-stack-amount'].includes(spec.id) && !['item','unknown'].includes(entry))
                            message='Connect an item stack inside a loop over Drops.';
                        if (spec['once-for-repeating'] && ['item-while-held','item-while-carried'].includes(context)
                            && !ancestors.includes('run-once')) message='Put Tell inside Debounce to avoid repeating chat.';
                        for (const socket of ['TEST','POSITION','NUMBER','STACK','ENTITY','MESSAGE','PLAYER','RECIPIENTS','VARIABLE_VALUE','MOB_subject','MOB_mount','MOB_equipment','MOB_colour']) markValues(linked(block,socket),context,entry,events);
                        for (const field of spec.fields) if (field.kind === 'action-message')
                            markValues(linked(block,'ACTION_'+field.id),context,entry,events);
                        if (message && context !== rootContext) warnings.push(message);
                        const list = linked(block,'LIST');
                        let childEntry = entry;
                        if (list) {
                            const source=idOf(list.type);
                            let type=source === 'world-list' ? 'world' : source === 'mobs-in-range' ? 'mob' : 'player';
                            let problem=null;
                            if (source === 'get-variable') type='unknown';
                            if (source === 'named-list') type=locals.get(list.getFieldValue('NAME').trim().toLowerCase()) || 'unknown';
                            if (source.startsWith('event-list-')) {
                                const name=source.slice('event-list-'.length);
                                type=name === 'items' ? 'item' : 'block';
                                if (!Object.hasOwn(events,name)) problem='“'+name+'” is not available from this event.';
                            }
                            warnBlock(list,problem);
                            list.getSvgRoot()?.classList.toggle('stem-invalid-value',!!problem);
                            if (problem) { warnings.push(problem); message ||= problem; }
                            if (source.endsWith('players-in-range') || source==='mobs-in-range') markValues(linked(list,'POSITION'),context,entry,events);
                            if (spec.id === 'for-each-world' && !['world','mob','player','unknown'].includes(type)) {
                                message ||= 'Connect a list of players, worlds or mobs.';
                                warnings.push(message);
                            }
                            if (spec.id === 'set-player-list') locals.set(block.getFieldValue('name').trim().toLowerCase(),type);
                            else childEntry=type;
                        }
                        warnBlock(block,message);
                        if (spec.children) mark(linked(block,'DO'),spec['inherits-context'] ? context : spec.children,
                            [...ancestors,spec.id],hat(spec) ? (spec.id==='on-item-drops' ? {...spec['event-values'],blocks:'Blocks'} : spec['event-values']) : events,
                            new Map(locals),childEntry);
                        if (spec['else-socket']) mark(linked(block,'ELSE'),context,[...ancestors,spec.id],events,new Map(locals),entry);
                        if (isSpawn(spec.id)) events={...events,['spawn:'+block.stemSpawnResult]:true};
                    }
                };
                const toList = (first,context,depth,procedureBody=null) => {
                    const out = [];
                    for (let block=first; block; block=block.getNextBlock()) {
                        const type = idOf(block.type);
                        if (proceduresEnabled && type === callProcedure && context !== rootContext) {
                            if (++count > Number(opts['max-blocks'] || 24) || depth > Number(opts['max-depth'] || 6))
                                throw new Error('This script has reached its block limit.');
                            if (!definitions().some(definition => definition.stemProcedure === block.stemProcedure))
                                throw new Error('“' + block.getFieldValue('TITLE') + '” has no definition. Undo the deletion or remove its calls.');
                            out.push({type,procedure:block.stemProcedure,...readProcedureArgs(block,definitionFor(block.stemProcedure))});
                            continue;
                        }
                        if (proceduresEnabled && type===procedureReturn) {
                            if (!procedureBody) throw new Error('Put Return inside a My Block definition.');
                            if (++count > Number(opts['max-blocks'] || 24) || depth > Number(opts['max-depth'] || 6))
                                throw new Error('This script has reached its block limit.');
                            out.push({type,value:toTypedOperand(linked(block,'VALUE'),procedureBody.stemReturnType || 'number')});
                            continue;
                        }
                        const spec = byId.get(type);
                        if (procedureBody && isSpawn(type)) throw new Error('Put Spawn Mob in the event instead of inside a My Block.');
                        if (!spec || (context === rootContext && !hat(spec)))
                            throw new Error('“' + (spec?.label || 'This loose block') + '” needs to be inside an event.');
                        if (++count > Number(opts['max-blocks'] || 24) || depth > Number(opts['max-depth'] || 6))
                            throw new Error('This script has reached its block limit.');
                        const node = {type};
                        for (const f of spec.fields) {
                            if (f.kind === 'variable-name') node[f.id] = variableFrom(block);
                            else if (f.kind === 'variable-value') node[f.id] = toMessage(linked(block,'VARIABLE_VALUE'));
                            else if (f.kind === 'action-npc') node[f.id] = toNpc(linked(block,'ACTION_'+f.id));
                            else if (f.kind === 'action-player') node[f.id] = toPlayer(linked(block,'ACTION_'+f.id));
                            else if (f.kind === 'action-message') node[f.id] = toText(linked(block,'ACTION_'+f.id));
                            else if (effectAction(type) && effectNumbers.has(f.id)) node[f.id] = toNumber(linked(block,'EFFECT_'+f.id));
                            else if (f.kind === 'expression') node[f.id] = toExpr(linked(block,'TEST'));
                            else if (f.kind === 'recipients') {
                                const recipient=linked(block,'RECIPIENTS');
                                const recipientType=idOf(recipient?.type || '');
                                if (!recipient) throw new Error('Connect a player, Minecraft username, or player list to Say.');
                                const types=recipient.outputConnection?.getCheck() || [];
                                node[f.id] = recipientType === 'current-player' || recipientType === eventBlockId('player')
                                    ? {kind:toPlayer(recipient)} : types.includes('StemcraftText')
                                    ? {kind:'named-player',name:toText(recipient)} : toPlayerList(recipient);
                            }
                            else if (f.kind === 'heal-target') {
                                const recipient=linked(block,'PLAYER');
                                const player=spec.id==='heal' && !itemUseEditor &&
                                    recipient?.outputConnection?.getCheck()?.includes('StemcraftEntity')
                                        ? toMob(recipient) : toPlayer(recipient);
                                node[f.id] = player==='player' ? 'current' : player;
                            }
                            else if (f.kind === 'player-list') node[f.id] = toPlayerList(linked(block,'LIST'));
                            else if (f.kind === 'position') node[f.id] = toPosition(linked(block,'POSITION'));
                            else if (f.kind === 'mutable-stack') {
                                const target = toItemObject(linked(block,'STACK'),true);
                                if (target !== 'entry-item') throw new Error('Connect a dropped stack from a loop over items.');
                                node[f.id] = target;
                            }
                            else if (f.kind === 'mob-reference') node[f.id] = toMob(linked(block,'MOB_'+f.id));
                            else if (f.kind === 'mob-text') node[f.id] = toText(linked(block,'MOB_'+f.id));
                            else if (f.kind === 'mob-equipment') {
                                const value=linked(block,'MOB_equipment');
                                node[f.id]=idOf(value?.type || '')==='literal' ? 'new:'+value.getFieldValue('TEXT').trim().toLowerCase()
                                    : toItemObject(value,true);
                            }
                            else if (f.kind === 'entity') node[f.id] = toEntity(linked(block,'ENTITY'));
                            else if (f.kind === 'number-value') node[f.id] = toNumber(linked(block,'NUMBER'));
                            else if (f.kind === 'say-value') node[f.id] = toMessage(linked(block,'MESSAGE'));
                            else if (f.kind === 'text-value') {
                                const message = linked(block,'MESSAGE')?.getFieldValue('TEXT');
                                if (!message?.trim() || message.length > 512) throw new Error('Enter a message of up to 512 characters.');
                                node[f.id] = message;
                            }
                            else if (f.kind === 'list-name') node[f.id] = listName(block.getFieldValue(f.id));
                            else if (f.kind !== 'event-player') node[f.id] = block.getFieldValue(f.id);
                        }
                        if (spec.children) {
                            const child = linked(block,'DO');
                            if (!child && !hat(spec)) throw new Error('Add at least one block inside “' + spec.label + '”.');
                            node.children = toList(child,spec['inherits-context'] ? context : spec.children,depth+1,procedureBody);
                        }
                        if (spec['else-socket'] && linked(block,'ELSE')) node.otherwise = toList(linked(block,'ELSE'),context,depth+1,procedureBody);
                        if (type==='tell' && unifiesSay) node['message-type']=block.getFieldValue('message-type') || 'info';
                        if (node.unit==='seconds' && (node.interval ?? (type==='while-active' ? node.every : 0))>60)
                            throw new Error('Choose at most 60 seconds, or switch the timer to ticks.');
                        if (isSpawn(spec.id)) node.result=block.stemSpawnResult;
                        if (block.stemLegacyCap != null) node['legacy-cap'] = block.stemLegacyCap;
                        out.push(node);
                    }
                    return out;
                };
                try {
                    refreshResultLabels();
                    const tops = workspace.getTopBlocks(true);
                    if (undo) undo.disabled = !workspace.getUndoStack().length;
                    const draft = block => {
                        const spec = byId.get(idOf(block.type));
                        return !spec || !hat(spec) || !linked(block,'DO');
                    };
                    const ordinaryTops = tops.filter(block => idOf(block.type) !== defineProcedure);
                    const executableTops = [], draftTops = [], children = [];
                    let pausedEvents = 0;
                    const markPaused = (block, problem) => {
                        const text = problem ? 'Saved as a draft. This event won’t run. ' + problem : null;
                        if (block.stemDraftWarning !== text) {
                            block.stemDraftWarning = text;
                            block.setWarningText(text,'stemcraft-draft-event');
                            refreshWarningTooltip(block);
                            block.getSvgRoot()?.classList.toggle('stem-draft-event',Boolean(text));
                        }
                    };
                    for (const block of ordinaryTops) {
                        if (!layoutEnabled) {
                            mark(block,rootContext);
                            children.push(...toList(block,rootContext,2));
                            continue;
                        }
                        const spec = byId.get(idOf(block.type));
                        if (draft(block)) {
                            if (spec && hat(spec)) {
                                markPaused(block,'Add a block under this event.');
                                pausedEvents++;
                            }
                            draftTops.push(block);
                            continue;
                        }
                        // Isolate each hat. An unfinished stack goes into layout drafts only,
                        // so neither part of it nor the older saved version can run.
                        const countBefore = count;
                        const warningStart = warnings.length;
                        let problem;
                        try {
                            mark(block,rootContext);
                            problem = warnings[warningStart];
                            if (!problem) children.push(...toList(block,rootContext,2));
                        } catch (error) {
                            if (!(error instanceof Error)) throw error;
                            problem = error.message;
                        }
                        warnings.length = warningStart;
                        markPaused(block,problem);
                        if (problem) {
                            count = countBefore;
                            draftTops.push(block);
                            pausedEvents++;
                        } else {
                            executableTops.push(block);
                        }
                    }
                    const savedRoot = {...lifetime,children};
                    if (layoutEnabled) {
                        const keys = new Map();
                        const labels = Object.create(null);
                        const stacks = Object.fromEntries(executableTops.map(block => {
                            const key = eventStackKey(keys,idOf(block.type));
                            for (const [chip,label] of Object.entries(block.stemResultLabels || {}))
                                labels[key+':'+chip] = label;
                            return [key,coordinates(block)];
                        }));
                        for (const block of workspace.getAllBlocks(false)) if (isSpawn(idOf(block.type)) &&
                            validResultLabel(block.stemResultLabels?.['spawned-mob']))
                            labels['spawn:'+block.stemSpawnResult] = block.stemResultLabels['spawned-mob'];
                        if (proceduresEnabled) for (const block of definitions())
                            stacks['procedure:'+block.stemProcedure] = coordinates(block);
                        const drafts = [...draftTops.map(block => ({...coordinates(block),
                            block:draftState(B.serialization.blocks.save(block,{addCoordinates:false,saveIds:false}))})),...unavailableDrafts];
                        const layout = {...(Object.keys(stacks).length ? {stacks} : {}),...(drafts.length ? {drafts} : {}),
                            ...(variablesEnabled && variableNames.size ? {variables:sortedVariables()} : {}),
                            ...(Object.keys(labels).length ? {'result-labels':labels} : {})};
                        if (Object.keys(layout).length) savedRoot['editor-layout'] = layout;
                        else delete savedRoot['editor-layout'];
                    }
                    if (notesEnabled) {
                        const notes = saveWorkspaceNotes(B,workspace);
                        if (addNote) addNote.disabled = notes.length >= workspaceNoteLimit;
                        if (notes.length > workspaceNoteLimit) throw new Error('Add at most 12 sticky notes.');
                        if (notes.length) savedRoot.notes = notes;
                        else delete savedRoot.notes;
                    }
                    if (proceduresEnabled) {
                        const seen = new Set();
                        const procedures = definitions().map(block => {
                            const id = block.stemProcedure;
                            if (!id || seen.has(id)) throw new Error('Make each My Block from the toolbox instead of duplicating its definition.');
                            seen.add(id);
                            return {id,name:procedureName(block.getFieldValue('TITLE'),block),
                                ...((block.stemParts || []).length ? {parts:block.stemParts} : {}),
                                ...(hasReturn(block) ? {returnType:block.stemReturnType || 'number'} : {}),
                                children:toList(linked(block,'DO'),'TIMER',3,block)};
                        });
                        const graph = new Map(procedures.map(procedure => [procedure.id,procedure.children]));
                        const checkCalls = (value,path) => {
                            if (Array.isArray(value)) { value.forEach(node=>checkCalls(node,path)); return; }
                            if (!value || typeof value!=='object') return;
                            if (value.type===callProcedure || value.kind===callProcedure) {
                                if (path.has(value.procedure)) throw new Error('My Blocks cannot call themselves, even through another block.');
                                if (!graph.has(value.procedure)) throw new Error('This call has no My Block definition.');
                                checkCalls(graph.get(value.procedure),new Set([...path,value.procedure]));
                            }
                            Object.values(value).forEach(child=>checkCalls(child,path));
                        };
                        for (const procedure of procedures) checkCalls(procedure.children,new Set([procedure.id]));
                        if (procedures.length) savedRoot.procedures = procedures;
                        else delete savedRoot.procedures;
                    }
                    input.value = JSON.stringify([savedRoot]);
                    delete input.dataset.rulesError;
                    status.classList.remove('is-error');
                    status.textContent = warnings.length ? '⚠ ' + warnings[0] + ' The script won’t run until this is fixed.' : '';
                    if (!warnings.length && pausedEvents)
                        status.textContent = pausedEvents === 1 ? '1 event is saved as a draft and won’t run.'
                            : pausedEvents + ' events are saved as drafts and won’t run.';
                    if (skippedDrafts) status.textContent += (status.textContent ? ' ' : '')
                        + 'Some saved drafts aren’t available in this editor. They’ll be kept when you save.';
                    status.hidden = !status.textContent;
                    return '';
                } catch (error) {
                    return showError(error.message);
                }
            };
            let skippedDrafts = 0;
            const unavailableDrafts = [];
            input.ruleSync = sync;
            input.ruleIsDragging = () => workspace?.isDragging() ?? false;
            // Browser recovery keeps the whole canvas, even before the user saves.
            // Incomplete hats in a server save are included only in editor layout.
            input.ruleDraftSnapshot = () => ({
                blocks: workspace.getTopBlocks(true).map(block => ({...coordinates(block),
                    block:draftState(B.serialization.blocks.save(block,{addCoordinates:false,saveIds:false}))})),
                notes: notesEnabled ? saveWorkspaceNotes(B,workspace) : [],
                variables:[...variableNames],
                viewport:{scale:workspace.scale,x:workspace.scrollX,y:workspace.scrollY}
            });
            let y = 30;
            const savedLayout = layoutEnabled ? lifetime['editor-layout'] : null;
            const positions = savedLayout?.stacks || {};
            const keys = new Map();
            const topPosition = key => Object.hasOwn(positions,key) && Number.isFinite(positions[key]?.x) &&
                Number.isFinite(positions[key]?.y) ? {x:positions[key].x,y:positions[key].y} : {x:32,y};
            B.Events.disable();
            try {
                if (recovering) for (const row of localDraft.blocks) {
                    B.serialization.blocks.append({...draftState(row.block,true),x:row.x,y:row.y},workspace);
                }
                if (!recovering) for (const node of lifetime.children || []) {
                    const data = fromList([node]);
                    const key = eventStackKey(keys,node.type);
                    const top = B.serialization.blocks.append({...data,...topPosition(key)},workspace);
                    draftResultLabels(top,Object.fromEntries(resultFields(top).map(field=>
                        [field.key,savedLayout?.['result-labels']?.[key+':'+field.key]])));
                    y += top.getHeightWidth().height + 44;
                }
                if (!recovering && proceduresEnabled) for (const procedure of lifetime.procedures || []) {
                    const body = fromList(procedure.children || [],0,procedure);
                    const top = B.serialization.blocks.append({type:name(defineProcedure),...topPosition('procedure:'+procedure.id),
                        fields:{TITLE:procedure.name}, extraState:{procedure:procedure.id,parts:procedure.parts || [],returnType:procedure.returnType || 'number'},
                        ...(body ? {inputs:{DO:{block:body}}} : {})},workspace);
                    y += top.getHeightWidth().height + 44;
                }
                for (const row of savedLayout?.drafts || []) {
                    if (recovering && registeredDraftTypes.has(row.block?.type)) continue;
                    const previous = new Set(workspace.getAllBlocks(false));
                    try {
                        B.serialization.blocks.append({...draftState(row.block,true),x:row.x,y:row.y},workspace);
                    } catch {
                        // Keep drafts from uninstalled extensions intact, and clear any
                        // partial Blockly tree if loading one threw after allocation.
                        workspace.getTopBlocks(false).filter(block => !previous.has(block)).forEach(block => block.dispose(false));
                        unavailableDrafts.push(row);
                        skippedDrafts++;
                    }
                }
                if (!recovering) for (const block of workspace.getAllBlocks(false)) if (isSpawn(idOf(block.type))) {
                    const alias = savedLayout?.['result-labels']?.['spawn:'+block.stemSpawnResult];
                    if (validResultLabel(alias)) block.stemResultLabels = {'spawned-mob':alias};
                }
                if (notesEnabled) for (const note of (recovering ? localDraft.notes : lifetime.notes) || [])
                    B.serialization.workspaceComments.append(readOnly ? {...note,movable:false,editable:false,deletable:false} : note,workspace);
                if (variablesEnabled && !readOnly) refreshVariablePalette(false);
                if (proceduresEnabled && !readOnly) refreshProcedures();
                workspace.clearUndo();
            } finally {
                B.Events.enable();
            }

            const editingEvents = new Set([B.Events.BLOCK_CHANGE, B.Events.BLOCK_CREATE,
                B.Events.BLOCK_DELETE, B.Events.BLOCK_MOVE]);
            if (notesEnabled) [B.Events.COMMENT_CHANGE,B.Events.COMMENT_CREATE,B.Events.COMMENT_DELETE,
                B.Events.COMMENT_MOVE,B.Events.COMMENT_RESIZE,B.Events.COMMENT_COLLAPSE].filter(Boolean)
                .forEach(event => editingEvents.add(event));
            workspace.addChangeListener(event => {
                if (!readOnly && editingEvents.has(event.type)) {
                    if (proceduresEnabled && (event.type === B.Events.BLOCK_DELETE || event.type === B.Events.BLOCK_CREATE
                        || event.type === B.Events.BLOCK_MOVE || event.type === B.Events.BLOCK_CHANGE && event.name === 'TITLE')) refreshProcedures();
                    sync();
                    input.dispatchEvent(new Event('stemcraft:script-edit', {bubbles:true}));
                }
            });
            sync();

            resize = new ResizeObserver(() => {
                if (!host.isConnected) return;
                B.svgResize(workspace);
                toolbox?.syncSearch?.(toolbox.getFlyout().isVisible());
            });
            resize.observe(host);
            B.svgResize(workspace);
            input.ruleRestoreViewport = camera => {
                if (camera && [camera.scale,camera.x,camera.y].every(Number.isFinite)) requestAnimationFrame(() => {
                    if (!host.isConnected) return;
                    workspace.setScale(Math.min(1.6,Math.max(.45,camera.scale)));
                    workspace.scroll(camera.x,camera.y);
                });
            };
            if (recovering) input.ruleRestoreViewport(localDraft.viewport);
            expand.onclick = () => {
                if (studio.classList.contains('blockly-stem-expanded')) { closeFull(); return; }
                studio.classList.add('blockly-stem-expanded');
                document.body.classList.add('blockly-stem-full-page');
                setFullscreenButton(true);
                B.svgResize(workspace);
            };
            studio.addEventListener('keydown',event => {
                if (event.key === 'Escape' && studio.classList.contains('blockly-stem-expanded') &&
                    !B.WidgetDiv.isVisible?.() && !B.DropDownDiv.isVisible?.()) {
                    closeFull(); expand.focus();
                }
            });
        } catch (error) {
            if (localDraft) root.setAttribute('data-rule-draft-unavailable','');
            showError('The Blockly workspace could not open. ' + error.message);
            dispose();
            mounts.delete(root);
        }
    }

    // Reuse the renderer's own SVG (including the toolbox's default inputs),
    // but leave all workspace state, listeners and keyboard interaction behind.
    function referencePreview(block,workspace) {
        const source = block.getSvgRoot();
        if (!source) return null;
        let bounds;
        try { bounds = source.getBBox(); }
        catch { return null; } // The row's text remains available if SVG measurement is unavailable.
        const {x,y,width,height} = bounds;
        if (![x,y,width,height].every(Number.isFinite) || width <= 0 || height <= 0) return null;
        const svg = document.createElementNS('http://www.w3.org/2000/svg','svg');
        const classes = [...workspace.getInjectionDiv().classList].filter(name => /-(renderer|theme)$/.test(name));
        svg.classList.add('reference-block-preview',...classes);
        svg.setAttribute('viewBox',[x-2,y-2,width+4,height+4].join(' '));
        svg.setAttribute('width',Math.ceil(width+4));
        svg.setAttribute('height',Math.ceil(height+4));
        svg.setAttribute('aria-hidden','true');
        svg.setAttribute('focusable','false');
        const art = source.cloneNode(true);
        art.removeAttribute('transform');
        for (const node of [art,...art.querySelectorAll('[tabindex]')]) node.removeAttribute('tabindex');
        svg.append(art);
        return svg;
    }

    function referenceRows(attributes) {
        const root = document.createElement('div');
        root.className = 'reference-workbench';
        root.setAttribute('aria-hidden','true');
        root.innerHTML = render({attributes},[],'',' disabled');
        document.body.append(root);
        let rows;
        try {
            bind(root.firstElementChild,null,result => { rows = result; });
            if (!rows) throw new Error(root.querySelector('[data-rule-status]').textContent);
            return rows;
        } finally { root.remove(); }
    }

    return {render,bind,referenceRows};
};
