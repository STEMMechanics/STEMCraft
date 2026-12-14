(() => {
    const main = document.querySelector('#block-reference');
    const filters = document.querySelector('#reference-filters');
    const status = document.querySelector('#reference-status');
    const results = document.querySelector('#reference-results');
    const create = (tag, text, attributes = {}) => {
        const node = document.createElement(tag);
        if (text != null) node.textContent = text;
        for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
        return node;
    };
    const makeFilter = (label, node) => {
        const wrapper = create('label', label);
        node.setAttribute('aria-label', label);
        wrapper.append(node);
        filters.append(wrapper);
        return node;
    };
    const select = (label, all, options) => {
        const node = makeFilter(label, create('select'));
        node.append(create('option', all, {value:''}));
        for (const value of options) node.append(create('option', value));
        return node;
    };

    try {
        let counter = 0;
        const editor = window.STEMCraftRulesEditor({
            esc: value => String(value).replace(/[&"<>'\u0060]/g, char => ({
                '&':'&amp;', '"':'&quot;', '<':'&lt;', '>':'&gt;', "'":'&#39;', '`':'&#96;'
            })[char]),
            iconSvg: () => '',
            updateMessage: 'Blockly could not load.',
            nextId: () => ++counter
        });
        const profiles = JSON.parse(main.dataset.profiles);
        const all = new Map();
        const unavailable = [];
        for (const [profile, attributes] of Object.entries(profiles)) {
            try {
                for (const row of editor.referenceRows(attributes)) {
                    const key = JSON.stringify([row.id, row.category, row.label, row.inputs, row.result, row.limits, row.help]);
                    if (!all.has(key)) all.set(key, {...row, profiles:[]});
                    all.get(key).profiles.push(profile);
                }
            } catch (error) {
                console.error('Could not read the ScriptBlocks palette for '+profile,error);
                unavailable.push(profile);
            }
        }
        if (!all.size) throw new Error('No block palettes could load.');
        const rows = [...all.values()].sort((a,b) => a.category.localeCompare(b.category) || a.label.localeCompare(b.label));
        if (unavailable.length) status.before(create('p', 'Could not load these palettes: '+unavailable.join(', ')+'. Reload to try again.', {role:'alert'}));
        const search = makeFilter('Find a block', create('input', null, {
            type:'search', placeholder:'Try “wait”, “mob” or “location”', autocomplete:'off'
        }));
        const categories = [...new Set(rows.map(row => row.category))];
        const category = select('Category','All categories',categories);
        const profile = select('Editor','All editors',Object.keys(profiles).filter(name => !unavailable.includes(name)));
        const table = create('table',null,{'aria-label':'ScriptBlocks reference'});
        const head = table.createTHead().insertRow();
        for (const title of ['Block','What it does','Inputs','Returns','Where to use it'])
            head.append(create('th', title, {scope:'col'}));
        const body = table.createTBody();
        const scroll = create('div',null,{class:'reference-table',tabindex:'0',role:'region','aria-label':'Block reference table'});
        scroll.append(table);
        results.append(scroll);
        const groups = new Map();
        for (const row of rows) {
            const tr = body.insertRow();
            const label = create('th', null, {scope:'row'});
            if (row.preview) label.append(row.preview);
            label.append(create('span', row.label || row.id, row.preview ? {class:'visually-hidden'} : {}));
            label.append(create('small', row.category));
            tr.append(label);
            const description = create('td',row.help);
            if (row.limits && !row.help?.includes(row.limits))
                description.append(create('small',row.limits,{class:'reference-limit'}));
            tr.append(description,create('td',row.inputs || 'None'),create('td',row.result),
                create('td',row.profiles.join(', ')));
            groups.set(tr,row);
        }
        function filter() {
            const terms = search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
            let visible = 0;
            for (const [tr,row] of groups) {
                const haystack = [row.id,row.label,row.help,row.category,row.inputs,row.result,row.limits,...row.profiles].join(' ').toLowerCase();
                const show = (!category.value || category.value === row.category) &&
                    (!profile.value || row.profiles.includes(profile.value)) && terms.every(term => haystack.includes(term));
                tr.hidden = !show;
                if (show) visible++;
            }
            status.textContent = visible ? visible + ' matching ' + (visible === 1 ? 'block' : 'blocks') : 'No blocks match. Try a different search or editor.';
            scroll.hidden = !visible;
        }
        search.addEventListener('input', filter);
        category.addEventListener('change', filter);
        profile.addEventListener('change', filter);
        filter();
    } catch (error) {
        console.error(error);
        status.textContent = 'The block reference couldn’t load. Reload this tab to try again.';
    }
})();
