(() => {
    const base = location.pathname.replace(/\/$/, '');
    const editorVersion = document.body.dataset.editorVersion || '';
    const updateMessage = 'The editor was updated. Reload this page before continuing.';
    const q = selector => document.querySelector(selector);
    const esc = value => String(value ?? '').replace(/[&<>"']/g, ch => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[ch]));
    const apiUrl = (module, endpoint) => base + '/api/' + module + '/' + (endpoint || 'data');
    const clone = value => value == null ? value : JSON.parse(JSON.stringify(value));

    let modules = [];
    let activeId = null;
    let viewLoadSequence = 0;
    let activeData = null;
    let activeQuery = {};
    let savedViewSignature = null;
    let configRevision = null;
    let configCheckInFlight = false;
    let lastWarnedView = null;
    let pendingViewWrites = 0;
    let itemLease = null;
    let acquiringItemLease = null;
    const itemLeaseHeader = 'X-STEMCraft-Item-Lease';
    let viewActionSequence = 0;
    let viewActions = new Map();
    let viewDraftDirty = false;
    let savedSubmitState = null;
    let ruleEditorSequence = 0;
    const ruleEditor = window.STEMCraftRulesEditor({esc, iconSvg, clone, updateMessage, nextId:() => ++ruleEditorSequence});
    let itemDraftTimer = null;
    let itemDraftForRender = null;
    let itemDraftConflict = null;
    let itemDraftStorageWarned = false;
    let itemAwaitingSavedView = null;

    const sidebar = q('#editorSidebar');
    const sidebarToggle = q('#sidebarToggle');
    const sidebarClose = q('#sidebarClose');
    const sidebarRailToggle = q('#sidebarRailToggle');
    const sidebarLayout = window.matchMedia('(max-width: 56rem)');
    const desktopMenuPreference = 'stemcraft-editor-sidebar-desktop';
    let desktopSidebarOpen = true;
    let mobileSidebarOpen = false;
    try { desktopSidebarOpen = localStorage.getItem(desktopMenuPreference) !== 'closed'; }
    catch { /* Navigation still works when storage is unavailable. */ }

    function applySidebar() {
        const mobile = sidebarLayout.matches;
        const open = mobile ? mobileSidebarOpen : desktopSidebarOpen;
        document.body.classList.toggle('sidebar-open', mobile && open);
        document.body.classList.toggle('sidebar-closed', mobile && !open);
        document.body.classList.toggle('sidebar-compact', !mobile && !open);
        sidebar.inert = mobile && !open;
        if (mobile && open) {
            sidebar.setAttribute('role', 'dialog');
            sidebar.setAttribute('aria-modal', 'true');
            sidebar.setAttribute('aria-label', 'Editor menu');
        } else {
            sidebar.removeAttribute('role');
            sidebar.removeAttribute('aria-modal');
            sidebar.removeAttribute('aria-label');
        }
        q('main').inert = mobile && open;
        sidebarToggle.setAttribute('aria-expanded', String(open));
        sidebarToggle.setAttribute('aria-label', open ? 'Hide editor menu' : 'Show editor menu');
        sidebarRailToggle.setAttribute('aria-expanded', String(desktopSidebarOpen));
        sidebarRailToggle.setAttribute('aria-label', desktopSidebarOpen ? 'Collapse editor menu' : 'Expand editor menu');
        sidebarRailToggle.title = desktopSidebarOpen ? 'Collapse menu' : 'Expand menu';
        sidebarRailToggle.querySelector('path').setAttribute('d', desktopSidebarOpen
            ? 'M4 5h16v14H4z M9 5v14m7-10-3 3 3 3'
            : 'M4 5h16v14H4z M9 5v14m4-10 3 3-3 3');
    }

    function setSidebar(open, moveFocus = false) {
        const mobile = sidebarLayout.matches;
        if (mobile) mobileSidebarOpen = open;
        else {
            desktopSidebarOpen = open;
            try { localStorage.setItem(desktopMenuPreference, open ? 'open' : 'closed'); }
            catch { /* A private browser tab may block preference storage. */ }
        }
        applySidebar();
        if (moveFocus) (mobile ? (open ? sidebarClose : sidebarToggle) : sidebarRailToggle).focus();
    }

    function closeMobileSidebar() {
        if (sidebarLayout.matches && mobileSidebarOpen) setSidebar(false, true);
    }

    sidebarLayout.addEventListener('change', () => {
        const focusWasInMenu = sidebar.contains(document.activeElement);
        mobileSidebarOpen = false;
        applySidebar();
        if (focusWasInMenu && sidebar.inert) sidebarToggle.focus();
    });
    applySidebar();
    sidebarToggle.onclick = () => setSidebar(sidebarToggle.getAttribute('aria-expanded') !== 'true', true);
    sidebarRailToggle.onclick = () => setSidebar(!desktopSidebarOpen, true);
    sidebarClose.onclick = () => setSidebar(false, true);
    q('#sidebarBackdrop').onclick = closeMobileSidebar;
    sidebar.addEventListener('keydown', event => {
        if (event.key === 'Escape' && sidebarLayout.matches && mobileSidebarOpen) {
            event.preventDefault();
            setSidebar(false, true);
        } else if (event.key === 'Tab' && sidebarLayout.matches && mobileSidebarOpen) {
            const items = [...sidebar.querySelectorAll('a[href], button:not([disabled])')].filter(item => item.getClientRects().length);
            const target = event.shiftKey && document.activeElement === items[0] ? items.at(-1) :
                !event.shiftKey && document.activeElement === items.at(-1) ? items[0] : null;
            if (target) { event.preventDefault(); target.focus(); }
        }
    });

    async function request(url, options = {}) {
        let response;
        const headers = new Headers(options.headers || {});
        headers.set('X-STEMCraft-Editor-Version', editorVersion);
        try { response = await fetch(url, {...options, headers}); }
        catch (error) { throw new Error('Could not connect to the server. Try again when it is back online.'); }
        const liveVersion = response.headers.get('X-STEMCraft-Editor-Version');
        if (liveVersion && liveVersion !== editorVersion) {
            showEditorUpdate();
            throw new Error(updateMessage);
        }
        const type = response.headers.get('content-type') || '';
        const value = type.includes('json') ? await response.json() : await response.text();
        if (!response.ok) {
            const message = typeof value === 'object' ? (value.message || value.error || JSON.stringify(value)) : value;
            throw Object.assign(new Error(response.status === 401 ? 'Your editor session ended. Open the editor again and sign in.' :
                message || 'The server could not finish that action. Try again.'), {status:response.status});
        }
        return value;
    }

    const toastStack = q('#editorToasts');
    const toastRecords = new Map();
    const toastDuration = 6500;
    const ordinaryToastLimit = 4;

    function dismissToast(record) {
        clearTimeout(record.timer);
        toastRecords.delete(record.key);
        const hadFocus = record.element.contains(document.activeElement);
        record.element.remove();
        if (hadFocus) {
            const target = record.returnFocus?.isConnected && record.returnFocus.getClientRects().length
                ? record.returnFocus : q('#pageTitle');
            target.focus({preventScroll:true});
        }
    }

    function notice(message, tone = 'info', {key = message, scope = 'editor', actions = []} = {}) {
        const existing = toastRecords.get(key);
        if (existing?.message === message && existing.tone === tone) {
            existing.restart();
            return;
        }
        if (existing) dismissToast(existing);
        // Keep the stack small without ever hiding a decision that still needs a reply.
        if (!actions.length) {
            const ordinary = [...toastRecords.values()].filter(record => !record.actionable);
            if (ordinary.length >= ordinaryToastLimit) dismissToast(ordinary[0]);
        }

        const element = document.createElement('div');
        element.className = 'editor-toast';
        element.dataset.tone = tone;
        const row = document.createElement('div');
        row.className = 'editor-toast-row';
        const content = document.createElement('p');
        content.className = 'editor-toast-message';
        content.textContent = message;
        const dismiss = document.createElement('button');
        dismiss.type = 'button';
        dismiss.className = 'editor-toast-dismiss';
        dismiss.setAttribute('aria-label', 'Dismiss notification');
        dismiss.textContent = '×';
        row.append(content, dismiss);
        element.append(row);
        const previousFocus = document.activeElement;
        const record = {key, scope, element, message, tone, actionable:actions.length > 0,
            returnFocus:toastStack.contains(previousFocus) ? q('#pageTitle') : previousFocus, timer:null,
            restart() {
                clearTimeout(record.timer);
                if (tone !== 'error' && tone !== 'warning' && !actions.length && !element.matches(':hover, :focus-within'))
                    record.timer = setTimeout(() => dismissToast(record), toastDuration);
            }};
        dismiss.onclick = () => dismissToast(record);
        if (actions.length) {
            const buttons = document.createElement('div');
            buttons.className = 'editor-toast-actions';
            for (const action of actions) {
                const button = document.createElement('button');
                button.type = 'button';
                button.className = 'button small' + (action.primary ? ' primary' : '');
                button.textContent = action.label;
                button.onclick = () => {
                    if (action.run() !== false) dismissToast(record);
                };
                buttons.append(button);
            }
            element.append(buttons);
        }
        element.addEventListener('mouseenter', () => clearTimeout(record.timer));
        element.addEventListener('mouseleave', record.restart);
        element.addEventListener('focusin', () => clearTimeout(record.timer));
        element.addEventListener('focusout', () => queueMicrotask(() => {
            if (element.isConnected) record.restart();
        }));
        element.addEventListener('keydown', event => {
            if (event.key === 'Escape') { event.stopPropagation(); dismissToast(record); }
        });
        toastRecords.set(key, record);
        toastStack.append(element);
        // Separate, pre-existing live regions announce the text without stealing focus.
        q(tone === 'error' || tone === 'warning' ? '#editorToastAlert' : '#editorToastStatus').replaceChildren(
            document.createTextNode(message));
        record.restart();
    }

    function clearViewToasts() {
        for (const record of toastRecords.values()) {
            if (record.scope === 'view') dismissToast(record);
        }
    }

    function showEditorUpdate() {
        notice(updateMessage, 'warning', {key:updateMessage, actions:[
            {label:'Reload editor', primary:true, run:() => location.reload()}
        ]});
    }

    function setStatus() { }

    function loading(message) {
        return '<div class="loading" role="status"><span class="loading-spinner" aria-hidden="true"></span><span>' + esc(message) + '</span></div>';
    }

    function draftConflictNotice(message) {
        notice(message, 'warning', {key:'draft-conflict', scope:'view', actions:[
            {label:'Reload', primary:true, run:() => {
                notice('Reloading the latest configuration…');
                if (activeId) openModule(activeId, activeQuery, 'none');
                return false; // Opening the view clears only its own notifications.
            }},
            {label:'Keep draft', run:() => {}}
        ]});
    }

    function moduleInfo() { return modules.find(module => module.id === activeId); }

    function querySuffix(query) {
        const params = new URLSearchParams(Object.entries(query || {}).filter(([, value]) => value !== undefined && value !== null && value !== ''));
        const value = params.toString();
        return value ? '?' + value : '';
    }

    function itemKey(id) {
        return String(id || '').replace(/^[^:]*:/, '').trim().toLowerCase().replaceAll('_', '-');
    }

    function leaseHeaders(lease) {
        return lease ? {[itemLeaseHeader]:lease.token} : {};
    }

    async function loadModuleData(id, query = {}) {
        const lease = id === 'items' && itemKey(query.item) === itemLease?.id ? itemLease : null;
        return request(apiUrl(id, 'view') + querySuffix(query), {headers:leaseHeaders(lease)});
    }

    function sendItemLease(id, op, lease = null, keepalive = false) {
        return request(apiUrl('items', 'lease') + querySuffix({item:id, op}), {
            method:op ? 'POST' : 'GET', cache:'no-store', keepalive, headers:leaseHeaders(lease)
        });
    }

    function releaseItemLease(lease, keepalive = false) {
        if (lease) sendItemLease(lease.id, 'release', lease, keepalive).catch(() => {});
    }

    function itemLeaseState() { return activeData?.state?.itemLease; }

    // Session storage is private to this tab (including a refresh). The
    // opaque scope also isolates different editor logins and item sources.
    function itemDraftKey() {
        const meta = activeData?.state?.itemDraft, item = itemLeaseState();
        return activeId === 'items' && meta?.scope && item?.id
            ? 'stemcraft-item-draft-v1:' + meta.scope + ':' + item.id : null;
    }

    function readItemDraft() {
        const key = itemDraftKey();
        if (!key) return null;
        try {
            const raw = sessionStorage.getItem(key);
            if (!raw) return null;
            const draft = JSON.parse(raw);
            if (typeof draft.revision === 'string' && draft.fields && typeof draft.fields === 'object') return draft;
        } catch { /* Blocked storage can't prevent editing or saving an item. */ }
        return null;
    }

    function clearItemDraft() {
        clearTimeout(itemDraftTimer);
        itemDraftTimer = null;
        const key = itemDraftKey();
        if (key) try { sessionStorage.removeItem(key); } catch { /* Storage may be disabled. */ }
    }

    function captureItemFields(form) {
        const fields = Object.create(null);
        for (const input of form.elements) {
            const type = input.dataset.fieldType;
            if (!input.name || !type || input.disabled || input.readOnly ||
                (input.type === 'radio' && !input.checked) || ['password','file'].includes(input.type)) continue;
            let value = input.value;
            // Keep raw JSON, including unfinished edits. The visible widget
            // binds this saved value on restore, not just its backing input.
            if (['checkbox','checkbox-group','multiselect'].includes(type)) value = fieldInputValue(input);
            const canvas = input.ruleDraftSnapshot?.();
            fields[input.name] = canvas ? {value,canvas} : {value};
        }
        return fields;
    }

    function draftFieldSignature(field) {
        if (!field) return '';
        if (!field.canvas) return JSON.stringify(field);
        const {viewport, ...canvas} = field.canvas;
        return JSON.stringify({canvas});
    }

    function flushItemDraft() {
        clearTimeout(itemDraftTimer);
        itemDraftTimer = null;
        const form = q('#item-form'), key = itemDraftKey();
        if (!key || !form?.draftBase || !viewDraftDirty || itemDraftConflict?.hidden || itemDraftConflict?.unavailable) return;
        try {
            const all = captureItemFields(form);
            const fields = Object.fromEntries(Object.entries(all).filter(([name,field]) =>
                draftFieldSignature(form.draftBase[name]) !== draftFieldSignature(field)));
            const viewport = Object.fromEntries(Object.entries(all).filter(([,field]) => field.canvas)
                .map(([name,field]) => [name,field.canvas.viewport]));
            if (!Object.keys(fields).length && !itemDraftConflict) {
                sessionStorage.removeItem(key);
                return;
            }
            const draft = {revision:itemDraftConflict?.draft.revision || activeData.state.itemDraft.revision,
                fields, viewport, scroll:window.scrollY};
            const json = JSON.stringify(draft);
            if (json.length > 900000) throw new Error('draft too large');
            sessionStorage.setItem(key,json);
        } catch {
            if (!itemDraftStorageWarned) {
                itemDraftStorageWarned = true;
                notice('This tab couldn’t keep a draft. Save before reloading.', 'warning');
            }
        }
    }

    function scheduleItemDraft() {
        if (!itemDraftKey()) return;
        clearTimeout(itemDraftTimer);
        itemDraftTimer = setTimeout(flushItemDraft,180);
    }

    function showStaleItemDraft(draft) {
        itemDraftConflict = {draft,hidden:true};
        renderItemLeaseBanner();
        notice('This item was saved elsewhere. Your local draft is still in this tab.', 'warning', {
            key:'stale-item-draft', scope:'view', actions:[{label:'View draft', primary:true, run:() => {
                if (!activeData?.writable) {
                    notice('Wait for the other editor to finish before opening your draft.', 'warning');
                    return false;
                }
                itemDraftConflict.hidden = false;
                restoreItemDraft(draft);
                notice('This draft is for an older version. Copy the changes you want to keep before discarding it.', 'warning');
            }}]
        });
    }

    function restoreItemDraft(draft) {
        const form = q('#item-form');
        if (!form?.draftBase || !activeData?.writable) return;
        const base = form.draftBase, initial = form.initialValues;
        itemDraftForRender = draft;
        viewDraftDirty = true;
        try { renderModule(); }
        finally { itemDraftForRender = null; }
        const restored = q('#item-form');
        if (!restored) return;
        restored.draftBase = base;
        restored.initialValues = initial;
        if (restored.querySelector('[data-rule-draft-unavailable]')) itemDraftConflict = {draft,unavailable:true};
        const sequence = viewLoadSequence;
        if (Number.isFinite(draft.scroll)) requestAnimationFrame(() => {
            if (sequence === viewLoadSequence) window.scrollTo(0,draft.scroll);
        });
        renderItemLeaseBanner();
    }

    function recoverItemDraft() {
        const draft = readItemDraft();
        if (!draft) return;
        if (draft.revision !== activeData.state.itemDraft.revision) return showStaleItemDraft(draft);
        if (!activeData.writable) {
            notice('Your local draft is still here. It will reopen when the item is available for editing.');
            return;
        }
        restoreItemDraft(draft);
        if (!itemDraftConflict?.unavailable) notice('Restored your unsaved changes from this tab.', 'success');
    }

    function ensureItemLease(id) {
        const sequence = viewLoadSequence;
        if (itemLease?.id === id && !itemLease.lost) return Promise.resolve(itemLease);
        if (acquiringItemLease?.sequence === sequence && acquiringItemLease.id === id) return acquiringItemLease.promise;
        const state = itemLeaseState();
        if (state?.id !== id || state.status === 'read-only') return Promise.reject(new Error('This item is view-only.'));
        if (state.status === 'held') return Promise.reject(new Error('Someone else is editing this item. Try again when they finish.'));
        const pending = {sequence, id, promise:null};
        acquiringItemLease = pending;
        pendingViewWrites++;
        pending.promise = (async () => {
            try {
                const result = await sendItemLease(id, 'acquire', itemLease?.id === id ? itemLease : null);
                const lease = {id, token:result.token, nextRenewal:Date.now() + 20000, lost:false};
                if (sequence !== viewLoadSequence) {
                    releaseItemLease(lease);
                    throw new Error('The item page has changed.');
                }
                itemLease = lease;
                state.status = 'owned';
                return lease;
            } catch (error) {
                if (sequence === viewLoadSequence && error.status === 409) state.status = 'held';
                throw error;
            } finally {
                if (acquiringItemLease === pending) acquiringItemLease = null;
                pendingViewWrites--;
                if (sequence === viewLoadSequence) renderItemLeaseBanner();
            }
        })();
        renderItemLeaseBanner();
        return pending.promise;
    }

    async function cancelItemEdit() {
        if ((viewDraftDirty || itemDraftConflict) && !window.confirm('Discard your unsaved changes to this item?')) return;
        const lease = itemLease;
        const sequence = viewLoadSequence;
        pendingViewWrites++;
        try {
            if (lease) await sendItemLease(lease.id, 'release', lease);
            if (itemLease === lease) itemLease = null;
            if (sequence === viewLoadSequence) {
                clearItemDraft();
                viewDraftDirty = false;
                itemDraftConflict = null;
                await openModule(activeId, activeQuery, 'none');
            }
        } catch (error) {
            if (sequence === viewLoadSequence) notice(error.message, 'error');
        } finally { pendingViewWrites--; }
    }

    function renderItemLeaseBanner() {
        const banner = q('[data-item-lease-banner]');
        const state = itemLeaseState();
        if (!banner || !state) return;
        const lost = !!itemLease?.lost;
        const status = state.status;
        const pending = acquiringItemLease?.sequence === viewLoadSequence;
        const message = itemDraftConflict?.unavailable ? 'Some blocks in this draft aren’t available in this editor version. Your draft is still in this tab.'
            : itemDraftConflict ? 'This draft is for an older version of the item and can’t be saved over the current version.'
            : status === 'held' ? (viewDraftDirty
            ? 'Someone else is editing this item. Your draft is still here. Save when they finish.'
            : 'Someone else is editing this item. You can still view it or make a copy.')
            : status === 'read-only' ? 'You’re viewing this item.'
            : pending ? 'Starting your edit…'
            : status === 'owned' && !lost ? 'You’re editing this item.'
            : lost && viewDraftDirty ? 'Your draft is still here. Save to continue.'
            : '';
        banner.querySelector('[data-item-lease-message]').textContent = message;
        banner.dataset.itemLeaseStatus = status;
        const cancel = banner.querySelector('[data-item-edit-cancel]');
        cancel.hidden = (!viewDraftDirty && !itemDraftConflict) || pending;
        cancel.onclick = cancelItemEdit;
        banner.hidden = !message && cancel.hidden;
        updateSaveButtons(q('#item-form'));
    }

    function renewActiveItemLease() {
        const lease = itemLease;
        if (document.hidden || !lease || lease.lost || Date.now() < lease.nextRenewal) return;
        // The heartbeat continues while a participant is editing in an Advanced dialog.
        lease.nextRenewal = Date.now() + 20000;
        sendItemLease(lease.id, 'renew', lease).catch(() => {
            if (itemLease === lease) lease.nextRenewal = Date.now() + 4000;
        });
    }

    async function checkItemLease(sequence) {
        const state = itemLeaseState();
        if (!state || state.status === 'read-only') return;
        const lease = itemLease?.id === state.id ? itemLease : null;
        const {status} = await sendItemLease(state.id, null, lease);
        if (sequence !== viewLoadSequence || editorInteractionInProgress() || status === state.status) return;
        if (lease && status !== 'owned') lease.lost = true;
        if (!viewDraftDirty && activeData.writable !== (status !== 'held')) {
            if (lease?.lost) itemLease = null;
            await openModule(activeId, activeQuery, 'none');
            return;
        }
        state.status = status;
        renderItemLeaseBanner();
    }

    window.addEventListener('pagehide', () => {
        flushItemDraft();
        releaseItemLease(itemLease, true);
    });

    const ICON_PATHS = {
        food: 'M12 7c-6-5-11 2-7 8 2 4 4 6 7 3 3 3 5 1 7-3 4-6-1-13-7-8Zm0 0c0-3 2-4 4-4',
        settings: 'M10 3h4l.5 2.4 1.4.6 2-1.3 2.4 2.4-1.3 2 .6 1.4 2.4.5v4l-2.4.5-.6 1.4 1.3 2-2.4 2.4-2-1.3-1.4.6-.5 2.4h-4l-.5-2.4-1.4-.6-2 1.3-2.4-2.4 1.3-2-.6-1.4L2 15v-4l2.4-.5.6-1.4-1.3-2 2.4-2.4 2 1.3 1.4-.6L10 3Zm2 6.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 0 0 0-7Z',
        armour: 'm7 4 3 2h4l3-2 5 4-3 4-2-1v9H7v-9l-2 1-3-4 5-4Z',
        tool: 'M14 4h7v7l-3-2-8 8 1 1-3 3-5-5 3-3 1 1 8-8-1-2Z',
        search: 'M16 10a6 6 0 1 1-12 0 6 6 0 0 1 12 0Zm-2 4 6 6',
        gamepad: 'M7 7h10a4 4 0 0 1 4 4l1 5a2 2 0 0 1-3 2l-3-3H8l-3 3a2 2 0 0 1-3-2l1-5a4 4 0 0 1 4-4Zm0 3v4m-2-2h4m6-1h1m2 2h1',
        potion: 'M9 3h6 M10 3v6l-5 7a3 3 0 0 0 2 5h10a3 3 0 0 0 2-5l-5-7V3 M7 15h10',
        arrow: 'M4 20 20 4 M13 4h7v7 M4 14v6h6',
        mob: 'M4 4h16v16H4z M8 9h2 M14 9h2 M9 15h6',
        grid: 'M3 3h7v7H3z M14 3h7v7h-7z M14 14h7v7h-7z M3 14h7v7H3z',
        package: 'm12 3 9 5-9 5-9-5 9-5Z M3 8v9l9 5 9-5V8 M12 13v9 M7.5 5.5l9 5',
        scroll: 'M8 4h11v16H7a3 3 0 0 1-3-3V6a2 2 0 0 1 2-2h2Zm0 0v13a3 3 0 0 0 3 3 M11 8h5 M11 12h5',
        users: 'M16 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2 M10 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm7-7.8a4 4 0 0 1 0 7.6 M20 21v-2a4 4 0 0 0-3-3.87',
        boxes: 'M3 7 12 3l9 4-9 4-9-4Zm0 0v10l9 4 9-4V7 M12 11v10 M7.5 5l9 4',
        cube: 'm12 3 9 5v8l-9 5-9-5V8l9-5Zm0 0v18 M3 8l9 5 9-5',
        components: 'M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z',
        tree: 'M12 3 5 10h4l-5 6h6v5h4v-5h6l-5-6h4l-7-7Z',
        undo: 'M9 14 4 9l5-5M4 9h10a5 5 0 0 1 0 10h-3',
        'add-note': 'M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v8l-8 8H9Zm4 0v-6a2 2 0 0 1 2-2h6M7 8h6m-3-3v6',
        help: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Zm-2.4 6.5a2.5 2.5 0 1 1 4 2c-1 .65-1.6 1.1-1.6 2.2m0 3.3h.01',
        'expand-corners': 'M8 4H4v4m12-4h4v4M4 16v4h4m12-4v4h-4',
        'shrink-corners': 'M4 8h4V4m12 4h-4V4M8 20v-4H4m12 4v-4h4',
        'arrow-left': 'M19 12H5m7-7-7 7 7 7',
        chevron: 'm6 9 6 6 6-6',
        circle: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z',
        globe: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18Z',
        server: 'M5 4h14a2 2 0 0 1 2 2v4H3V6a2 2 0 0 1 2-2Zm-2 6v6h18v-6M3 16v2a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-2M7 7h1m-1 6h1m-1 5h1'
    };

    function iconSvg(icon = 'grid') {
        const key = icon === 'world' ? 'globe' : icon;
        const path = Object.hasOwn(ICON_PATHS, key) ? ICON_PATHS[key] : /^[a-z][a-z0-9_-]*$/i.test(key || 'grid') ? ICON_PATHS.grid : null;
        if (!path) return esc(icon || '•');
        return '<svg class="ui-icon module-icon-svg" viewBox="0 0 24 24" focusable="false" aria-hidden="true"><path d="' + path + '"></path></svg>';
    }

    const MENU_GROUPS = [
        ['Create', ['items', 'mobs', 'loot', 'quests', 'agriculture', 'minigames']],
        ['World', ['worlds']],
        ['Manage', ['players', 'server', 'packs', 'settings']]
    ];

    const menuModules = () => modules.filter(module => !module.hiddenFromNavigation);

    // The sidebar scrolls, so keep the collapsed labels outside its clipping box.
    const moduleTooltip = document.createElement('div');
    moduleTooltip.className = 'module-tooltip';
    moduleTooltip.hidden = true;
    moduleTooltip.setAttribute('aria-hidden','true'); // The buttons already have accessible names.
    document.body.append(moduleTooltip);
    const hideModuleTooltip = () => { moduleTooltip.hidden = true; };
    function showModuleTooltip(button) {
        if (!document.body.classList.contains('sidebar-compact')) return;
        const rect = button.getBoundingClientRect();
        moduleTooltip.textContent = button.getAttribute('aria-label');
        moduleTooltip.style.left = (rect.right + 12) + 'px';
        moduleTooltip.style.top = Math.max(18, Math.min(window.innerHeight - 18, rect.top + rect.height/2)) + 'px';
        moduleTooltip.hidden = false;
    }
    sidebar.addEventListener('scroll',hideModuleTooltip,true);
    sidebarLayout.addEventListener('change',hideModuleTooltip);
    sidebarRailToggle.addEventListener('click',hideModuleTooltip);

    function renderNav() {
        const nav = q('#moduleNav');
        hideModuleTooltip();
        const previous = nav.contains(document.activeElement) ? document.activeElement : null;
        const previousModule = previous?.closest('.module-nav-group')?.dataset.navGroup;
        const previousPage = previous?.dataset.navPage;
        const renderModuleButton = module => {
            const active = module.id === activeId;
            const items = active && Array.isArray(activeData?.sidebarItems) ? activeData.sidebarItems : [];
            let lastGroup = '';
            const submenu = items.length ? '<div class="module-subnav" role="group" aria-label="' + esc(module.title) + ' pages">' + items.map(item => {
                const group = item.group || '';
                const heading = group && group !== lastGroup ? '<h3 class="module-subnav-heading">' + esc(group) + '</h3>' : '';
                lastGroup = group;
                const actionKey = registerViewAction(item.action);
                return heading + '<button class="module-subnav-link' + (item.active ? ' active' : '') + '" type="button" data-view-action="' +
                    esc(actionKey) + '" data-nav-page="' + esc(item.id) + '"' + (item.active ? ' aria-current="page"' : '') +
                    '><span class="module-subnav-icon" aria-hidden="true">' + iconSvg(item.icon) +
                    '</span><span>' + esc(item.label) + '</span></button>';
            }).join('') + '</div>' : '';
            return '<div class="module-nav-group" data-nav-group="' + esc(module.id) +
                '"><button class="module-nav-link' + (active ? ' active' : '') + '" data-module="' + esc(module.id) +
                '" type="button" aria-label="' + esc(module.title) + '"' + (active && !items.some(item => item.active) ? ' aria-current="page"' : '') +
                '><span class="module-icon" aria-hidden="true">' + iconSvg(module.icon) +
                '</span><span title="' + esc(module.title) + '">' + esc(module.title) + '</span></button>' + submenu + '</div>';
        };
        const remaining = new Map(menuModules().map(module => [module.id, module]));
        const sections = MENU_GROUPS.map(([label, ids]) => [label, ids.flatMap(id => {
            const module = remaining.get(id);
            remaining.delete(id);
            return module ? [module] : [];
        })]);
        if (remaining.size) sections.push(['More', [...remaining.values()]]);
        q('#moduleNavGroups').innerHTML = sections.filter(([, entries]) => entries.length).map(([label, entries], index) =>
            '<section class="module-nav-section" aria-labelledby="editor-menu-group-' + index + '">' +
            '<h2 id="editor-menu-group-' + index + '" class="module-nav-heading">' + esc(label) + '</h2>' +
            entries.map(renderModuleButton).join('') + '</section>'
        ).join('');
        nav.querySelectorAll('[data-module]').forEach(button => {
            button.onclick = () => { hideModuleTooltip(); closeMobileSidebar(); openModule(button.dataset.module); };
            button.onpointerenter = () => showModuleTooltip(button);
            button.onpointerleave = () => { if (!button.matches(':focus-visible')) hideModuleTooltip(); };
            button.onfocus = () => { if (button.matches(':focus-visible')) showModuleTooltip(button); };
            button.onblur = hideModuleTooltip;
            button.onkeydown = event => { if (event.key === 'Escape') hideModuleTooltip(); };
        });
        if (previousModule && !sidebar.inert) {
            const group = [...nav.querySelectorAll('[data-nav-group]')].find(row => row.dataset.navGroup === previousModule);
            const page = previousPage && [...(group?.querySelectorAll('[data-nav-page]') || [])].find(row => row.dataset.navPage === previousPage);
            (page || group?.querySelector('[data-module]'))?.focus({preventScroll:true});
        }
    }

    function readEditorRoute() {
        const params = new URLSearchParams(location.search);
        const requestedId = params.get('module');
        params.delete('module');
        if (modules.some(module => module.id === requestedId))
            return {id: requestedId, query: Object.fromEntries(params)};
        return {id: ['items', 'loot', 'quests'].find(id => menuModules().some(module => module.id === id)) || menuModules()[0]?.id || modules[0].id,
            query: {}};
    }

    function writeEditorRoute(id, query, mode) {
        if (mode === 'none') return;
        const params = new URLSearchParams(querySuffix(query));
        params.set('module', id);
        params.sort();
        const current = new URLSearchParams(location.search);
        current.sort();
        if (current.toString() === params.toString()) return;
        const url = location.pathname + '?' + params.toString() + location.hash;
        if (mode === 'replace') history.replaceState(history.state, '', url);
        else history.pushState(null, '', url);
    }

    async function openModule(id, query = {}, historyMode = 'push') {
        flushItemDraft();
        itemDraftConflict = null;
        itemAwaitingSavedView = null;
        if (itemLease && (id !== 'items' || itemKey(query.item) !== itemLease.id)) {
            const old = itemLease;
            itemLease = null;
            releaseItemLease(old);
        }
        writeEditorRoute(id, query, historyMode);
        const requestSequence = ++viewLoadSequence;
        activeId = id;
        activeQuery = {...query};
        activeData = null;
        savedViewSignature = null;
        lastWarnedView = null;
        viewDraftDirty = false;
        renderNav();
        q('#topbarActions').replaceChildren();
        q('#topbarBack').replaceChildren();
        q('#topbarBack').hidden = true;
        const info = moduleInfo();
        q('#pageTitle').textContent = info?.title || 'STEMCraft Editor';
        q('#workspace').innerHTML = loading('Opening editor…');
        clearViewToasts();
        try {
            const data = await loadModuleData(id, query);
            if (requestSequence !== viewLoadSequence) return;
            savedViewSignature = viewSignature(data);
            activeData = data;
            savedSubmitState = JSON.stringify(data.state || {});
            renderModule();
            recoverItemDraft();
            setStatus('Ready');
        } catch (error) {
            if (requestSequence !== viewLoadSequence) return;
            q('#workspace').innerHTML = '<div class="empty">' + esc(error.message) + '</div>';
            notice(error.message, 'error');
            setStatus('Could not open', true);
        }
    }

    function renderModule() {
        if (!activeData) return;
        if (Array.isArray(activeData.components)) return renderDeclarativeView(activeData);
        q('#workspace').innerHTML = '<div class="empty">This editor has not supplied a WebView.</div>';
    }

    function viewActionButton(action, extraClass = '', small = true) {
        if (!action) return '';
        const key = registerViewAction(action);
        const variant = ['primary', 'good', 'warn', 'danger'].includes(action.variant) ? ' ' + esc(action.variant) : '';
        return '<button class="button' + (small ? ' small' : '') + variant + (extraClass ? ' ' + extraClass : '') + '" type="button" data-view-action="' +
            esc(key) + '">' + esc(action.label) + '</button>';
    }

    function registerViewAction(action) {
        const key = 'view-action-' + (++viewActionSequence);
        viewActions.set(key, action);
        return key;
    }

    function viewBadges(badges) {
        return (Array.isArray(badges) ? badges : []).map(badge =>
            '<span class="pill ' + (['good', 'bad', 'warn'].includes(badge.tone) ? esc(badge.tone) : '') + '">' + esc(badge.text) + '</span>').join('');
    }

    function formatValidationError(error) {
        const text = String(error || 'Validation failed.');
        const mapping = /^(.*?)\s+must be a mapping\.?$/i.exec(text);
        if (!mapping) return '<li>' + esc(text) + '</li>';
        const location = mapping[1];
        const yamlPath = /^(.*\.(?:ya?ml))\.(.+)$/i.exec(location);
        const source = yamlPath ? yamlPath[1] : location;
        const path = yamlPath ? yamlPath[2] : '';
        return '<li class="validation-error"><strong>Expected a YAML object</strong><span>' + esc(source) +
            (path ? ' → ' + esc(path) : '') + '</span><small>Use named fields under this path (for example, <code>id: value</code>), not a single value or list.</small></li>';
    }

    function pathParts(path) { return String(path || '').split('.').filter(Boolean); }

    function getPath(root, path) {
        return pathParts(path).reduce((value, key) => value == null ? undefined : value[key], root);
    }

    function setPath(root, path, value) {
        const parts = pathParts(path);
        let parent = root;
        for (let index = 0; index < parts.length - 1; index++) {
            const part = parts[index];
            const nextIsIndex = /^\d+$/.test(parts[index + 1]);
            if (parent[part] == null) parent[part] = nextIsIndex ? [] : {};
            parent = parent[part];
        }
        if (parts.length) parent[parts[parts.length - 1]] = value;
    }

    function fieldValue(field, stateBound) {
        if (!stateBound && activeData?.writable && Object.hasOwn(itemDraftForRender?.fields || {},field.name))
            return itemDraftForRender.fields[field.name].value;
        let value = field.value;
        if (stateBound && activeData?.state && field.name) value = getPath(activeData.state, field.name);
        return value;
    }

    function inputAttributes(attributes) {
        return Object.entries(attributes || {}).filter(([name]) => /^[a-zA-Z][a-zA-Z0-9_-]*$/.test(name))
            .map(([name, value]) => value === true ? ' ' + esc(name) : ' ' + esc(name) + '="' + esc(value) + '"').join('');
    }

    const materialGroups = [
        {id: 'food', label: 'Food', icon: 'food', match: /APPLE|CARROT|BREAD|_STEW|_SOUP|_PIE|COOKED_|COOKIE|MELON_SLICE|POTATO|STEAK|BERRIES|HONEY_BOTTLE/},
        {id: 'tools', label: 'Tools', icon: 'tool', match: /_SWORD$|_PICKAXE$|_AXE$|_HOE$|_SHOVEL$|^BOW$|CROSSBOW|^MACE$|TRIDENT|^SHEARS$|FISHING_ROD/},
        {id: 'armour', label: 'Armour', icon: 'armour', match: /_HELMET$|_CHESTPLATE$|_LEGGINGS$|_BOOTS$|^SHIELD$|^ELYTRA$/},
        {id: 'blocks', label: 'Blocks', icon: 'cube', match: /_PLANKS$|_LOG$|_WOOL$|_CONCRETE$|_TERRACOTTA$|_BLOCK$|^DIRT$|^STONE$|^GLASS$|^COBBLESTONE$|^SAND$|_BRICKS$/},
        {id: 'potions', label: 'Potions & arrows', icon: 'potion', match: /(^|_)POTION$|(^|_)ARROW$/}
    ];
    const popularMaterials = ['APPLE','BREAD','IRON_SWORD','IRON_PICKAXE','LEATHER_BOOTS','SHIELD','OAK_PLANKS','STONE',
        'POTION','TIPPED_ARROW','EMERALD','DIAMOND'];
    function materialGroup(value) {
        if (value.includes(':') && !value.startsWith('minecraft:')) return {id:'custom', icon:'package'};
        const base = value.replace(/^minecraft:/, '').toUpperCase();
        return materialGroups.find(group => group.match.test(base)) || {id:'other', icon:'package'};
    }
    function materialIcon(value) {
        const group = materialGroup(value);
        return '<span class="material-icon material-icon--' + group.id + '">' + iconSvg(group.icon) + '</span>';
    }
    function materialId(value) {
        return value.includes(':') ? value.toLowerCase() : 'minecraft:' + value.toLowerCase();
    }
    function optionCaption(label, id = '') {
        return '<span class="option-caption"><strong>' + esc(label) + '</strong>' +
            (id ? '<small class="minecraft-id">' + esc(id) + '</small>' : '') + '</span>';
    }
    function materialPickerField(field, value, common, disabled) {
        const options = field.options || [];
        const current = options.find(option => option.value === value);
        const id = 'material-picker-' + (++viewActionSequence);
        return '<div class="webview-field' + (field.wide ? ' wide' : '') + '" data-material-picker>' +
            '<span class="field-title" id="' + id + '-label">' + esc(field.label) + '</span>' +
            '<input type="hidden"' + common + ' value="' + esc(value || '') + '"' + disabled +
            (field.required ? ' data-picker-required' : '') + '>' +
            '<button type="button" class="material-open" data-material-open aria-haspopup="dialog" aria-labelledby="' + id +
            '-label ' + id + '-value"' + disabled + '><span id="' + id + '-value" data-material-value>' +
            materialIcon(value) + optionCaption(current?.label || 'Choose a Minecraft item', current ? materialId(current.value) : '') + '</span>' +
            '<span class="material-open-hint">' + iconSvg('search') + '<span>' + (current ? 'Change' : 'Browse') + '</span></span></button>' +
            (field.help ? '<small class="field-help">' + esc(field.help) + '</small>' : '') +
            '<dialog class="editor-dialog material-dialog" aria-labelledby="' + id + '-title" data-material-options="' +
                esc(JSON.stringify(options)) + '"><div class="dialog-head"><h2 id="' + id +
                '-title">Choose a Minecraft item</h2><button class="button dialog-close" type="button" data-material-close aria-label="Close picker">×</button></div>' +
            '<label class="material-search"><span>Search items</span><input type="search" data-material-search placeholder="Try apple, boots or oak" autofocus></label>' +
            '<div class="material-filters" role="group" aria-label="Item category"></div>' +
            '<p class="material-result-status" role="status"></p><div class="material-results"></div>' +
            '<button class="button material-more" data-material-more type="button" hidden>Show more</button></dialog></div>';
    }
    function bindMaterialPicker(picker) {
        const trigger = picker.querySelector('[data-material-open]');
        const value = picker.querySelector('input[type=hidden]');
        const dialog = picker.querySelector('dialog');
        const search = dialog.querySelector('[data-material-search]');
        const results = dialog.querySelector('.material-results');
        const filters = dialog.querySelector('.material-filters');
        const more = dialog.querySelector('[data-material-more]');
        const options = JSON.parse(dialog.dataset.materialOptions);
        const isCustom = option => option.value.includes(':') && !option.value.startsWith('minecraft:');
        const categories = [{id:'popular',label:'Popular'}, ...materialGroups,
            ...(options.some(isCustom) ? [{id:'custom',label:'Custom items'}] : []), {id:'all',label:'All items'}];
        let activeSelection = null;
        let returnFocus = trigger;
        let category = 'popular', limit = 24;
        const filter = () => {
            const words = search.value.toLowerCase().trim().split(/\s+/).filter(Boolean);
            const resultsList = words.length ? options.filter(option => words.every(word =>
                (option.label.toLowerCase() + ' ' + materialId(option.value)).includes(word)))
                : category === 'popular' ? popularMaterials.map(id => options.find(option => materialId(option.value) === materialId(id))).filter(Boolean)
                : options.filter(option => category === 'all' || (category === 'custom' ? isCustom(option) :
                    !isCustom(option) && materialGroup(option.value).id === category));
            filters.querySelectorAll('button').forEach(button =>
                button.setAttribute('aria-pressed', String(!words.length && button.dataset.category === category)));
            dialog.querySelector('.material-result-status').textContent = resultsList.length
                ? (words.length ? resultsList.length + ' matches' : category === 'popular' ? 'Try one of these, or search all items.' :
                    resultsList.length + ' items') : 'No items found. Try a different search.';
            results.innerHTML = resultsList.slice(0, limit).map(option =>
                '<button type="button" class="material-tile" data-material-option="' + esc(option.value) + '" aria-pressed="' +
                (option.value === value.value) + '">' + materialIcon(option.value) + optionCaption(option.label, materialId(option.value)) + '</button>').join('');
            more.hidden = resultsList.length <= limit;
        };
        filters.innerHTML = categories.map(group => '<button type="button" class="button" data-category="' + group.id + '">' +
            esc(group.label) + '</button>').join('');
        filters.onclick = event => {
            const button = event.target.closest('[data-category]');
            if (!button) return;
            category = button.dataset.category; search.value = ''; limit = 24; filter();
        };
        search.oninput = () => { limit = 24; filter(); };
        search.onkeydown = event => {
            if (event.key === 'Enter') {
                event.preventDefault();
                results.querySelector('button')?.focus();
            }
        };
        more.onclick = () => { limit += 24; filter(); };
        results.onclick = event => {
            const button = event.target.closest('[data-material-option]');
            const selected = options.find(option => option.value === button?.dataset.materialOption);
            if (!selected) return;
            if (activeSelection) {
                activeSelection(selected);
                // Restore focus even when a successful selection triggers a recipe rerender elsewhere.
                dialog.close();
                return;
            }
            value.value = selected.value;
            picker.querySelector('[data-material-value]').innerHTML = materialIcon(selected.value) + optionCaption(selected.label, materialId(selected.value));
            trigger.querySelector('.material-open-hint span').textContent = 'Change';
            value.dispatchEvent(new Event('change', {bubbles: true}));
            dialog.close();
        };
        picker.openMaterialPicker = (selection = null, focus = trigger, selected = '') => {
            activeSelection = selection;
            returnFocus = focus;
            if (selection) value.value = selected;
            category = 'popular'; limit = 24; search.value = ''; filter(); dialog.showModal(); search.focus();
        };
        trigger.onclick = () => picker.openMaterialPicker();
        dialog.querySelector('[data-material-close]').onclick = () => dialog.close();
        dialog.addEventListener('close', () => {
            // Native close events are queued. An older close must not clear a newly opened picker.
            if (dialog.open) return;
            returnFocus.focus();
            activeSelection = null;
        });
    }

    function effectListField(field, value, common, disabled) {
        return '<div class="webview-field wide" data-effect-list' + (disabled ? ' data-read-only' : '') +
            ' data-effect-options="' + esc(JSON.stringify(field.options || [])) +
            '" data-popular-effects="' + esc(field.attributes?.$popular || '') + '">' +
            '<input type="hidden"' + common + ' value="' + esc(value || '[]') + '"' + disabled + '>' +
            (field.help ? '<p class="field-help">' + esc(field.help) + '</p>' : '') +
            '<div class="effect-rows"></div><p class="effect-empty muted">No effects yet.</p>' +
            (disabled ? '' : '<button type="button" class="button effect-add" data-effect-add>＋ Add effect</button>') + '</div>';
    }

    function bindEffectList(container) {
        const value = container.querySelector('input[type=hidden]');
        const rows = container.querySelector('.effect-rows');
        const empty = container.querySelector('.effect-empty');
        const add = container.querySelector('[data-effect-add]');
        const options = JSON.parse(container.dataset.effectOptions);
        const popular = new Set(container.dataset.popularEffects.split('|'));
        const disabled = container.hasAttribute('data-read-only') ? ' disabled' : '';
        const menu = selected => [[true, 'Common effects'], [false, 'More Minecraft effects']].map(([common, label]) =>
            '<optgroup label="' + label + '">' + options.filter(option => popular.has(option.value) === common)
                .map(option => '<option value="' + esc(option.value) + '"' +
                    (selected === option.value ? ' selected' : '') + '>' + esc(option.label) + '</option>').join('') + '</optgroup>'
        ).join('');
        const append = effect => {
            const row = document.createElement('div');
            row.className = 'effect-row';
            const unknown = effect.type && !options.some(option => option.value === effect.type);
            row.innerHTML =
                '<label><span class="field-title">Effect</span><select data-effect-type required' + disabled + '>' +
                '<option value="">Choose an effect</option>' +
                (unknown ? '<option selected value="' + esc(effect.type) + '">' + esc(effect.type) + '</option>' : '') +
                menu(effect.type) + '</select><small class="minecraft-id" data-effect-id></small></label>' +
                '<label data-effect-time><span class="field-title">Seconds</span><input data-effect-seconds type="number" ' +
                'min="1" max="107374182" step="1" required value="' + esc(effect.seconds ?? 15) + '"' + disabled + '></label>' +
                '<label><span class="field-title">Strength</span><input data-effect-level type="number" ' +
                'min="1" max="256" step="1" required value="' + esc(effect.level ?? 1) + '"' + disabled + '></label>' +
                (disabled ? '' : '<button type="button" class="button effect-remove" data-effect-remove>Remove effect</button>');
            rows.append(row);
        };
        const sync = () => {
            const selected = [...rows.children].map(row => {
                const type = row.querySelector('[data-effect-type]').value;
                const time = row.querySelector('[data-effect-time]');
                const seconds = time.querySelector('input');
                const instant = ['minecraft:instant_health', 'minecraft:instant_damage', 'minecraft:saturation'].includes(type);
                time.hidden = instant;
                seconds.disabled = instant || Boolean(disabled);
                row.querySelector('[data-effect-id]').textContent = type;
                const level = row.querySelector('[data-effect-level]').valueAsNumber;
                return {type, seconds: instant ? 1 : seconds.valueAsNumber, level};
            });
            value.value = JSON.stringify(selected);
            empty.hidden = selected.length > 0;
            if (add) add.textContent = selected.length ? '＋ Add another effect' : '＋ Add effect';
        };
        JSON.parse(value.value).forEach(append);
        sync();
        const edited = () => { sync(); value.dispatchEvent(new Event('change', {bubbles:true})); };
        rows.addEventListener('input', edited);
        rows.addEventListener('change', edited);
        rows.addEventListener('click', event => {
            const remove = event.target.closest('[data-effect-remove]');
            if (!remove) return;
            remove.closest('.effect-row').remove();
            edited();
            add.focus();
        });
        if (add) add.onclick = () => {
            append({});
            edited();
            rows.lastElementChild.querySelector('select').focus();
        };
    }

    const recipeModes = [['shaped', 'Match this pattern'], ['shapeless', 'Any order']];
    function recipeCard(row, options, disabled) {
        const editable = row.editable && !disabled;
        const optionById = new Map(options.map(option => [materialId(option.value), option]));
        const caption = raw => raw ? materialIcon(raw) +
            optionCaption(optionById.get(raw)?.label || raw, raw) : optionCaption('Empty');
        const grid = Array.from({length:9}, (_, i) => {
            const raw = row.grid?.[i] ? materialId(row.grid[i]) : '';
            if (!editable) return '<div class="crafting-recipe-cell" aria-label="Slot ' + (i + 1) + '">' +
                '<div class="crafting-recipe-ingredient">' + caption(raw) + '</div></div>';
            return '<div class="crafting-recipe-cell" data-crafting-cell data-value="' + esc(raw) + '">' +
                '<button class="crafting-recipe-ingredient" type="button" data-crafting-slot="' + i +
                '" aria-haspopup="dialog" aria-label="Choose ingredient for slot ' + (i + 1) + '">' + caption(raw) + '</button>' +
                '<button type="button" class="crafting-recipe-clear" data-crafting-clear aria-label="Clear slot ' +
                (i + 1) + '"' + (!raw ? ' hidden' : '') + '>×</button></div>';
        }).join('');
        const title = row.title || 'New recipe';
        let details = !row.grid ? '<p class="muted">This ' + esc(row.mode.replaceAll('_',' ')) + ' recipe is managed in its pack.</p>' :
            '<p>' + esc(recipeModes.find(mode => mode[0] === row.mode)?.[1] || row.mode) +
            ' · Makes ' + esc(row.amount) + '</p><div class="crafting-recipe-grid">' + grid + '</div>';
        if (editable) details = '<label>Recipe type<select data-crafting-mode>' + recipeModes.map(([id,label]) =>
            '<option value="' + id + '"' + (id === row.mode ? ' selected' : '') + '>' + label + '</option>').join('') +
            '</select></label><p class="muted" data-crafting-hint></p><div class="crafting-recipe-grid">' + grid + '</div>' +
            '<label class="crafting-recipe-quantity">Items made per craft<input type="number" min="1" max="99" step="1" ' +
            'data-crafting-amount value="' + esc(row.amount || 1) + '"></label>' +
            '<button class="button" type="button" data-crafting-remove>Remove recipe</button>';
        return '<section class="crafting-recipe-card" data-crafting-row="' + esc(row.key || '') + '"><h3>' +
            esc(title) + '</h3>' + details + '</section>';
    }

    function craftingRecipeField(field, value, common, disabled) {
        let saved;
        try { saved = typeof value === 'string' ? JSON.parse(value || 'null') : value; } catch { saved = null; }
        const options = field.options || [];
        const recipes = saved?.rows || [];
        const writable = !disabled && field.attributes?.['$allow-add'] === 'true';
        return '<div class="webview-field wide crafting-recipe"' + (writable ? ' data-crafting-recipe' : '') +
            '><p class="muted" data-crafting-empty' + (recipes.length ? ' hidden' : '') + '>No recipes yet.</p>' +
            '<div data-crafting-rows>' + recipes.map(row => recipeCard(row,options,!writable)).join('') + '</div>' +
            (writable ? '<input type="hidden"' + common + ' value="' +
                esc(JSON.stringify({revision:saved.revision,changes:[]})) + '">' +
                '<button class="button" type="button" data-crafting-add>' + (recipes.length ? 'Add another recipe' : 'Add a recipe') + '</button>' +
                '<div class="crafting-picker-proxy">' +
                materialPickerField({...field,label:'Choose an ingredient',help:'',required:false,
                    options:options.map(option => ({...option,value:materialId(option.value)}))},'','','') + '</div>' : '') + '</div>';
    }

    function bindCraftingRecipe(root) {
        const field = root.querySelector('[data-field-type="crafting-recipe"]');
        const picker = root.querySelector('[data-material-picker]');
        const rows = root.querySelector('[data-crafting-rows]');
        const add = root.querySelector('[data-crafting-add]');
        const options = JSON.parse(picker.querySelector('dialog').dataset.materialOptions);
        const {revision} = JSON.parse(field.value);
        const removed = new Set();
        const sync = () => {
            const edits = [...rows.querySelectorAll('[data-crafting-dirty]')].map(card => ({
                key:card.dataset.craftingRow,mode:card.querySelector('[data-crafting-mode]').value,
                amount:card.querySelector('[data-crafting-amount]').valueAsNumber,
                grid:[...card.querySelectorAll('[data-crafting-cell]')].map(cell => cell.dataset.value)
            }));
            const value = JSON.stringify({revision,changes:[...edits,...[...removed].map(key => ({key,remove:true}))]});
            if (field.value !== value) {
                field.value = value; field.dispatchEvent(new Event('input',{bubbles:true}));
            }
            root.querySelector('[data-crafting-empty]').hidden = rows.childElementCount > 0;
            add.textContent = rows.childElementCount ? 'Add another recipe' : 'Add a recipe';
        };
        const bindRow = card => {
            const mode = card.querySelector('[data-crafting-mode]');
            if (!mode) return;
            const hint = () => card.querySelector('[data-crafting-hint]').textContent = mode.value === 'shapeless'
                ? 'Add one item to each slot you need. Players can put them anywhere.'
                : 'Use the slots like a crafting table. Leave spaces where the pattern should be empty.';
            const changed = () => { hint(); card.dataset.craftingDirty = ''; sync(); };
            hint();
            mode.onchange = changed;
            card.querySelector('[data-crafting-amount]').oninput = changed;
            card.querySelector('[data-crafting-remove]').onclick = () => {
                if (card.dataset.craftingRow) removed.add(card.dataset.craftingRow);
                card.remove(); sync(); add.focus();
            };
            card.querySelectorAll('[data-crafting-cell]').forEach(cell => {
                const button = cell.querySelector('[data-crafting-slot]');
                const clear = cell.querySelector('[data-crafting-clear]');
                const update = selected => {
                    const id = selected?.value || '';
                    if (id === cell.dataset.value) return;
                    cell.dataset.value = id;
                    button.innerHTML = id ? materialIcon(id) + optionCaption(selected.label,id) : optionCaption('Empty');
                    clear.hidden = !id; changed();
                };
                button.onclick = () => picker.openMaterialPicker(update,button,cell.dataset.value);
                clear.onclick = () => { update(null); button.focus(); };
            });
        };
        [...rows.children].forEach(bindRow);
        add.onclick = () => {
            rows.insertAdjacentHTML('beforeend',recipeCard({mode:'shaped',amount:1,editable:true,grid:[]},options,false));
            const card = rows.lastElementChild;
            bindRow(card);
            sync();
            card.querySelector('[data-crafting-mode]').focus();
        };
    }

    function itemSummaryField(field, value) {
        const type = field.type;
        const label = id => field.options?.find(option => String(option.value) === String(id))?.label || id;
        let content;
        if (type === 'effect-list' || type === 'checkbox-group') {
            let selection;
            try { selection = typeof value === 'string' ? JSON.parse(value || 'null') : value; }
            catch { selection = null; }
            const entries = type === 'effect-list' ? (Array.isArray(selection) ? selection.map(effect =>
                label(effect.type) + ' · Level ' + effect.level + ' · ' + effect.seconds + ' s') : [])
                : Object.entries(selection || {}).map(([id, amount]) => label(id) + ' · ' + amount);
            content = entries.length ? '<ul>' + entries.map(entry => '<li>' + esc(entry) + '</li>').join('') + '</ul>'
                : '<span class="muted">None</span>';
        } else if (type === 'material-picker' && value) {
            content = '<span class="item-material-summary">' + materialIcon(value) +
                optionCaption(label(value), materialId(value)) + '</span>';
        } else if (type === 'json') {
            const text = typeof value === 'string' ? value : value ? JSON.stringify(value, null, 2) : '';
            content = text && text !== '{}' ? '<details><summary>Show saved values</summary><pre>' +
                esc(text) + '</pre></details>' : '<span class="muted">None</span>';
        } else {
            const text = type === 'checkbox' ? (value === true || value === 'true' ? 'Yes' : 'No')
                : Array.isArray(value) ? value.map(label).join(', ') : label(value);
            content = text === '' || text == null ? '<span class="muted">Not set</span>' : esc(text);
        }
        // Keep the saved material available to the shared conditional-field renderer.
        // This value is not an editable control and the read-only form has no save action.
        const dependency = type === 'material-picker'
            ? '<input type="hidden" name="' + esc(field.name) + '" value="' + esc(value ?? '') + '">' : '';
        return '<div class="webview-field item-summary-field' + (field.wide ? ' wide' : '') + '"><div class="field-title">' +
            esc(field.label) + '</div><div class="item-summary-value">' + content + '</div>' + dependency + '</div>';
    }

    function viewField(field, stateBound = false, forceDisabled = false) {
        const type = field.type || 'text';
        const value = fieldValue(field, stateBound);
        const name = field.name || '';
        if (type === 'crafting-recipe' && forceDisabled) return craftingRecipeField(field, value, '', true);
        if (forceDisabled && itemLeaseState() && !activeData.writable && type !== 'rule-list' && type !== 'read-only-text') return itemSummaryField(field, value);
        // The item ID stays selectable in both item modes and is never submitted.
        const common = ' name="' + esc(name) + '" data-field-type="' + esc(type) + '"' + inputAttributes(field.attributes) +
            (stateBound ? ' data-state-bound="true"' : '') + (field.required ? ' required' : '') +
            (field.pattern ? ' pattern="' + esc(field.pattern) + '"' : '');
        const disabled = forceDisabled || (stateBound && !activeData?.writable) ? ' disabled' : '';
        let control = '';
        const options = Array.isArray(field.options) ? field.options : [];
        if (type === 'material-picker') return materialPickerField(field, value, common, disabled);
        if (type === 'rule-list') return ruleEditor.render(field, value, common, disabled);
        if (type === 'crafting-recipe') return craftingRecipeField(field, value, common, disabled);
        if (type === 'effect-list') return effectListField(field, value, common, disabled);
        if (type === 'choice-cards') {
            const cards = options.map(option => '<label class="choice-card"><input type="radio"' + common +
                ' value="' + esc(option.value) + '"' + (String(option.value) === String(value) ? ' checked' : '') + disabled +
                '><span class="choice-card-body"><span class="choice-card-icon">' +
                iconSvg(field.attributes?.['$icon-' + option.value] || 'package') + '</span><strong>' + esc(option.label) +
                '</strong><small>' + esc(field.attributes?.['$hint-' + option.value] || '') + '</small></span></label>').join('');
            return '<fieldset class="choice-cards' + (field.wide ? ' wide' : '') + '"><legend>' + esc(field.label) +
                '</legend><div class="choice-card-grid">' + cards + '</div></fieldset>';
        } else if (type === 'read-only-text') {
            control = '<input type="text" readonly spellcheck="false" data-read-only-field="' + esc(name) +
                '" value="' + esc(value ?? '') + '">';
        } else if (type === 'checkbox-group') {
            let selected = {};
            try { selected = typeof value === 'string' ? JSON.parse(value || '{}') : (value || {}); } catch (ignored) { }
            const settings = field.attributes || {};
            const choices = options.map(option => {
                const checked = Object.prototype.hasOwnProperty.call(selected, option.value);
                const amount = checked ? selected[option.value] : '';
                const label = option.label || option.value;
                return '<div class="choice-row" data-choice-search="' + esc(label.toLowerCase()) + '">' +
                    '<label class="choice-label"><input type="checkbox" data-choice-value="' + esc(option.value) + '"' + (checked ? ' checked' : '') +
                    (disabled ? ' disabled' : '') + '><span>' + esc(label) + '</span></label>' +
                    '<span class="choice-amount"><small>' + esc(settings['$amount-label'] || 'Value') + '</small><input type="number" data-choice-amount="' +
                    esc(option.value) + '" aria-label="' + esc((settings['$amount-label'] || 'Value') + ' for ' + label) + '" value="' + esc(amount) + '" min="' + esc(settings.$min || '0') + '"' +
                    (settings.$max ? ' max="' + esc(settings.$max) + '"' : '') + ' step="' + esc(settings.$step || '1') + '"' +
                    (checked ? '' : ' disabled') + (disabled ? ' disabled' : '') + '></span></div>';
            }).join('');
            const filter = options.length > 12 ? '<input class="choice-search" type="search" placeholder="Search ' +
                esc(field.label.toLowerCase()) + '" data-choice-search-input' + disabled + '>' : '';
            control = '<input type="hidden"' + common + ' data-checkbox-group><div class="choice-group">' + filter +
                (choices || '<span class="muted">No choices are available.</span>') + '</div>';
            const help = field.help ? '<small class="field-help">' + esc(field.help) + '</small>' : '';
            return '<div class="webview-field' + (field.wide ? ' wide' : '') + '"><span class="field-title">' + esc(field.label) +
                '</span>' + control + help + '</div>';
        } else if (type === 'select' || type === 'multiselect') {
            const selected = type === 'multiselect' ? new Set(Array.isArray(value) ? value.map(String) : String(value || '').split('|')) : null;
            if (type === 'select' && options.length > 12) {
                const listId = 'view-suggestions-' + (++viewActionSequence);
                control = '<input' + common + ' list="' + listId + '" type="text" value="' + esc(value || '') + '" placeholder="Search or choose"' +
                    (disabled ? ' disabled' : '') + '><datalist id="' + listId + '">' + options.map(option => '<option value="' +
                    esc(option.value) + '">' + esc(option.label) + '</option>').join('') + '</datalist>';
            } else if (type === 'multiselect' && options.length > 12) {
                const choices = options.map(option => '<label class="multi-choice-row" data-choice-search="' +
                    esc((option.label || option.value).toLowerCase()) + '"><input type="checkbox" data-multi-value="' + esc(option.value) + '"' +
                    (selected.has(String(option.value)) ? ' checked' : '') + (disabled ? ' disabled' : '') + '><span>' +
                    esc(option.label || option.value) + '</span></label>').join('');
                const filter = '<input class="choice-search" type="search" placeholder="Search ' + esc(field.label.toLowerCase()) +
                    '" data-choice-search-input' + disabled + '>';
                control = '<input type="hidden"' + common + ' data-multiselect-group><div class="multi-choice-group">' + filter + choices + '</div>';
            } else control = '<select' + common + (disabled ? ' disabled' : '') + (type === 'multiselect' ? ' multiple' : '') + '>' +
                options.map(option => {
                    const isSelected = type === 'multiselect' ? selected.has(String(option.value)) : String(option.value) === String(value ?? '');
                    return '<option value="' + esc(option.value) + '"' + (isSelected ? ' selected' : '') + '>' + esc(option.label) + '</option>';
                }).join('') + '</select>';
        } else if (type === 'textarea' || type === 'lines' || type === 'json') {
            let text = value;
            if (type === 'lines' && Array.isArray(text)) text = text.join('\n');
            if (type === 'json' && typeof text !== 'string') text = JSON.stringify(text ?? {}, null, 2);
            control = '<textarea class="' + (type === 'json' ? 'webview-json' : 'small-area') + '"' + common +
                (disabled ? ' disabled' : '') + ' placeholder="' + esc(field.placeholder || '') + '" spellcheck="' +
                (type === 'json' ? 'false' : 'true') + '">' + esc(text || '') + '</textarea>';
        } else if (type === 'checkbox') {
            const checked = value === true || value === 'true';
            control = '<input' + common + ' type="checkbox"' + (checked ? ' checked' : '') + (disabled ? ' disabled' : '') + '><span class="switch-track" aria-hidden="true"></span>';
            return '<label class="webview-field switch-field' + (field.wide ? ' wide' : '') + '"><span class="field-title">' +
                esc(field.label) + '</span><span class="field-control switch-field-control switch-control">' + control + '</span>' +
                (field.help ? '<small class="field-help">' + esc(field.help) + '</small>' : '') + '</label>';
        } else if (type === 'suggestion') {
            const listId = 'view-suggestions-' + (++viewActionSequence);
            control = '<input' + common + ' list="' + listId + '" type="text" value="' + esc(value || '') + '" placeholder="' +
                esc(field.placeholder || '') + '"' + (disabled ? ' disabled' : '') + '><datalist id="' + listId + '">' +
                (Array.isArray(field.options) ? field.options : []).map(option => '<option value="' + esc(option.value) + '">' +
                    esc(option.label) + '</option>').join('') + '</datalist>';
        } else if (['text', 'number', 'range', 'password', 'email', 'url', 'date', 'time', 'color', 'search', 'hidden', 'tel', 'datetime-local'].includes(type)) {
            control = '<input' + common + ' type="' + esc(type) + '" value="' + esc(value ?? '') + '" placeholder="' +
                esc(field.placeholder || '') + '"' + (disabled ? ' disabled' : '') + '>';
        } else {
            return '<div class="wide" data-unsupported-editor-field role="alert">' + esc(updateMessage) + '</div>';
        }
        const link = field.link ? '<button class="icon-button field-record-link" type="button" data-field-link-module="' + esc(field.link.module) +
            '" data-field-link-parameter="' + esc(field.link.parameter) + '" data-field-link-query="' +
            esc(JSON.stringify(field.link.query || {})) + '" data-field-link-prefix="' + esc(field.link.valuePrefix || '') +
            '" title="' + esc(field.link.label || 'Open related record') +
            '" aria-label="' + esc(field.link.label || 'Open related record') + '">…</button>' : '';
        const help = field.help ? '<small class="field-help">' + esc(field.help) + '</small>' : '';
        return '<label class="webview-field' + (field.wide ? ' wide' : '') + '"><span class="field-title">' + esc(field.label) +
            '</span><span class="field-control' + (link ? ' has-record-link' : '') + '">' + control + link + '</span>' + help + '</label>';
    }

    function fieldGrid(fields, columns = 2, stateBound = false, forceDisabled = false) {
        return '<div class="field-grid webview-grid" style="--webview-columns:' + boundedColumns(columns) + '">' +
            (Array.isArray(fields) ? fields.map(field => {
                const control = viewField(field, stateBound, forceDisabled);
                const dependency = field.attributes?.['$when-field'];
                if (!dependency) return control;
                const prefix = field.name.includes('.') ? field.name.slice(0, field.name.lastIndexOf('.') + 1) : '';
                return '<div class="conditional-field' + (field.wide ? ' wide' : '') + '" data-when-field="' +
                    esc(prefix + dependency) + '" data-when-values="' + esc(field.attributes['$when-values']) +
                    '">' + control + '</div>';
            }).join('') : '') + '</div>';
    }

    function refreshConditionalFields(root) {
        root.querySelectorAll('[data-when-field]').forEach(group => {
            const form = group.closest('form');
            const controls = form?.elements.namedItem(group.dataset.whenField);
            const dependency = controls instanceof RadioNodeList ? [...controls].find(control => control.checked) : controls;
            if (!dependency) return;
            const raw = dependency.type === 'checkbox' ? String(dependency.checked) : dependency.value;
            const visible = !isDisabled(dependency) && group.dataset.whenValues.split('|').includes(String(raw).trim().toLowerCase());
            const changed = group.hasAttribute('data-condition-ready') && group.hidden === visible;
            group.hidden = !visible;
            group.setAttribute('data-condition-ready', '');
            // The backing values stay intact. Inapplicable options do not enter the request.
            let boundary = group.querySelector(':scope > fieldset');
            if (!boundary) {
                boundary = document.createElement('fieldset');
                boundary.className = 'conditional-boundary';
                boundary.append(...group.childNodes);
                group.append(boundary);
            }
            boundary.disabled = !visible;
            if (changed && visible) {
                const named = boundary.querySelector('[name][data-state-bound]');
                if (named && named.name.endsWith('.target') && dependency.name.endsWith('.type')) {
                    const options = named.list ? [...named.list.options] : [];
                    if (named.type === 'text' && (!options.length || !options.some(option => option.value === named.value)))
                        named.value = '';
                }
                if (named) updateDraftField(named);
            }
        });
    }

    function advancedPopup(title, contents) {
        const id = 'advanced-' + (++viewActionSequence);
        return '<div class="advanced-options"><button type="button" class="button" data-advanced-open="' + id +
            '" aria-haspopup="dialog">' + iconSvg('components') + ' Advanced options</button>' +
            '<dialog class="editor-dialog advanced-dialog" id="' + id + '" aria-labelledby="' + id +
            '-title"><div class="dialog-head"><h2 id="' + id + '-title">' + esc(title) +
            '</h2><button type="button" class="button dialog-close" data-advanced-close aria-label="Close">×</button></div>' +
            '<p class="muted">These settings are optional. Choose Done, then save your changes in the main form.</p>' +
            '<div class="advanced-section-stack">' + contents + '</div><div class="dialog-actions"><button type="button" class="button primary" data-advanced-close>Done</button></div></dialog></div>';
    }

    function bindFormControls(root) {
        root.querySelectorAll('[data-material-picker]').forEach(bindMaterialPicker);
        root.querySelectorAll('[data-effect-list]').forEach(bindEffectList);
        root.querySelectorAll('[data-crafting-recipe]').forEach(bindCraftingRecipe);
        root.querySelectorAll('[data-rule-list]').forEach(node => {
            const name = node.querySelector('input[type=hidden]')?.name;
            const authored = Object.hasOwn(itemDraftForRender?.fields || {},name) ? itemDraftForRender.fields[name].canvas : null;
            if (authored) ruleEditor.bind(node, authored);
            else {
                ruleEditor.bind(node);
                if (Object.hasOwn(itemDraftForRender?.viewport || {},name))
                    node.querySelector('input[type=hidden]')?.ruleRestoreViewport?.(itemDraftForRender.viewport[name]);
            }
        });
        root.querySelectorAll('[data-advanced-open]').forEach(button => button.onclick = () => {
            const dialog = document.getElementById(button.dataset.advancedOpen);
            dialog.showModal();
            dialog.querySelectorAll('[data-advanced-close]').forEach(close => close.onclick = () => dialog.close());
        });
        root.querySelectorAll('[data-choice-search-input]').forEach(input => input.oninput = () => {
            const term = input.value.trim().toLowerCase();
            input.parentElement.querySelectorAll('[data-choice-search]').forEach(choice => {
                choice.hidden = !choice.dataset.choiceSearch.includes(term);
            });
        });
        refreshConditionalFields(root);
        const refresh = event => {
            if (event.target.name) refreshConditionalFields(root);
        };
        root.addEventListener('input', refresh);
        root.addEventListener('change', refresh);
    }

    function isDisabled(control) {
        return control.matches(':disabled');
    }

    function showFormFeedback(form, message, focus = true) {
        const feedback = form.querySelector(':scope > .dialog-feedback, :scope > .form-feedback');
        if (!feedback) return notice(message, 'warning');
        feedback.innerHTML = '<strong>Check your changes</strong><p>' + esc(message) + '</p>';
        feedback.hidden = false;
        if (focus) feedback.focus();
    }

    function validateVisibleForm(form, currentStepOnly = false) {
        if (form.querySelector('[data-unsupported-editor-field]')) {
            showFormFeedback(form, updateMessage);
            return false;
        }
        for (const control of form.elements) {
            if (control.dataset.fieldType === 'rule-list' && !isDisabled(control)) {
                const error = control.ruleSync?.() || control.dataset.rulesError;
                if (error) {
                    const disclosure = control.closest('details.advanced-inline');
                    if (disclosure) disclosure.open = true;
                    showFormFeedback(form, error); return false;
                }
            }
            const missingPicker = control.hasAttribute('data-picker-required') && !isDisabled(control) && !control.value;
            if (!missingPicker && (!control.willValidate || control.validity.valid)) continue;
            const step = control.closest('[data-dialog-step]');
            if (step?.hidden && currentStepOnly) continue;
            if (step?.hidden) form.showDialogStep?.(Number(step.dataset.dialogStep));
            const disclosure = control.closest('details.advanced-inline');
            if (disclosure) disclosure.open = true;
            if (missingPicker) {
                showFormFeedback(form, 'Choose a Minecraft item to start from.', false);
                control.closest('[data-material-picker]')?.querySelector('[data-material-open]')?.focus();
                return false;
            }
            const label = control.closest('label')?.querySelector('.field-title')?.textContent;
            const advanced = control.closest('.advanced-dialog');
            if (advanced && !advanced.open) advanced.showModal();
            if (advanced) {
                control.reportValidity();
            } else {
                showFormFeedback(form, (label ? label + ': ' : '') + control.validationMessage, false);
                control.reportValidity();
            }
            return false;
        }
        return true;
    }

    function boundedColumns(value) {
        const columns = Number(value);
        return Number.isInteger(columns) ? Math.max(1, Math.min(6, columns)) : 1;
    }

    function fieldInputValue(element, syncRules = true) {
        const type = element.dataset.fieldType || element.type;
        if (type === 'checkbox') return element.checked;
        if (type === 'multiselect') {
            const group = element.closest('[data-multiselect-group]')?.parentElement;
            if (group) return [...group.querySelectorAll('[data-multi-value]:checked')].map(choice => choice.dataset.multiValue);
            return [...element.selectedOptions].map(option => option.value);
        }
        if (type === 'checkbox-group') {
            const group = element.closest('[data-checkbox-group]')?.parentElement;
            const result = {};
            group?.querySelectorAll('[data-choice-value]:checked').forEach(choice => {
                const amount = group.querySelector('[data-choice-amount="' + CSS.escape(choice.dataset.choiceValue) + '"]');
                result[choice.dataset.choiceValue] = amount?.value === '' ? 1 : Number(amount?.value || 1);
            });
            return result;
        }
        if (type === 'lines') return String(element.value).split(/\r?\n/).map(line => line.trim()).filter(Boolean);
        if (type === 'number' || type === 'range') return element.value === '' ? null : Number(element.value);
        if (type === 'effect-list' || type === 'rule-list') {
            if (type === 'rule-list' && syncRules) element.ruleSync?.();
            return JSON.parse(element.value || '[]');
        }
        if (type === 'crafting-recipe') return JSON.parse(element.value || '{"mode":"none"}');
        if (type === 'json') {
            try { return JSON.parse(element.value || '{}'); }
            catch (error) { throw new Error('Enter valid JSON in “' + (element.closest('label')?.childNodes?.[0]?.textContent?.trim() || element.name) + '”.'); }
        }
        return element.value;
    }

    function openEditorDialog(title, body, submitLabel, onSubmit) {
        const dialog = q('#editor-dialog');
        dialog.innerHTML = '<form id="editor-dialog-form" novalidate><div class="dialog-head"><h2 id="editor-dialog-title">' + esc(title) +
            '</h2><button class="button dialog-close" type="button" data-dialog-close aria-label="Close">×</button></div>' + body +
            '<div class="dialog-feedback" role="alert" tabindex="-1" hidden></div><div class="dialog-actions"><button class="button" type="button" data-dialog-close>Cancel</button><button class="button primary" type="submit">' +
            esc(submitLabel) + '</button></div></form>';
        dialog.querySelectorAll('[data-dialog-close]').forEach(button => button.onclick = () => dialog.close());
        dialog.querySelector('#editor-dialog-form').onsubmit = async event => {
            event.preventDefault();
            if (event.target.querySelector('.advanced-dialog[open]') || event.target.advanceDialogStep?.()
                || !validateVisibleForm(event.target)) return;
            const submit = event.target.querySelector('[type="submit"]');
            if (submit.disabled) return;
            const label = submit.textContent;
            submit.disabled = true;
            submit.textContent = 'Saving…';
            try { await onSubmit(event.target, dialog); }
            finally { submit.disabled = false; submit.textContent = label; }
        };
        bindFormControls(dialog.querySelector('form'));
        dialog.showModal();
        return dialog.querySelector('form');
    }

    function setupDialogSteps(form, steps, submitLabel) {
        const sections = [...form.querySelectorAll('[data-dialog-step]')];
        const indicators = [...form.querySelectorAll('[data-step-indicator]')];
        const submit = form.querySelector('[type="submit"]');
        const back = document.createElement('button');
        back.type = 'button';
        back.className = 'button';
        back.textContent = 'Back';
        form.querySelector('.dialog-actions').prepend(back);
        let current = 0;
        form.showDialogStep = index => {
            current = index;
            for (const [position, section] of sections.entries()) section.hidden = position !== index;
            for (const [position, item] of indicators.entries()) {
                item.classList.toggle('is-current', position === index);
                item.classList.toggle('is-complete', position < index);
                if (position === index) item.setAttribute('aria-current', 'step');
                else item.removeAttribute('aria-current');
            }
            back.hidden = index === 0;
            submit.textContent = index < steps.length - 1 ? 'Next' : submitLabel;
            form.querySelector('.dialog-feedback').hidden = true;
            sections[index]?.querySelector('h3')?.focus();
        };
        back.addEventListener('click', () => form.showDialogStep(Math.max(0, current - 1)));
        form.advanceDialogStep = () => {
            if (current === steps.length - 1) return false;
            if (validateVisibleForm(form, true)) form.showDialogStep(current + 1);
            return true;
        };
        form.showDialogStep(0);
    }

    function starterCard(starter, attribute) {
        return '<button type="button" class="starter-card" ' + attribute + '>' +
            '<span class="starter-icon">' + iconSvg(starter.icon) + '</span><span><strong>' +
            esc(starter.title) + '</strong><small>' + esc(starter.description) + '</small></span><span aria-hidden="true">＋</span></button>';
    }

    function openStarterPicker(action) {
        const starters = Array.isArray(action.result?.starters) ? action.result.starters : [];
        if (!starters.length) return;
        const cards = starters.map((starter, index) => starterCard(starter, 'data-choose-starter="' + index + '"')).join('');
        const form = openEditorDialog(action.label, '<div class="starter-grid">' + cards + '</div>', '', () => {});
        form.querySelector('button[type="submit"]').remove();
        form.querySelectorAll('[data-choose-starter]').forEach(card => card.onclick = () => {
            const selection = starters[Number(card.dataset.chooseStarter)];
            if (!selection?.action) return;
            form.closest('dialog').close();
            dispatchViewAction(selection.action);
        });
    }

    function openDeclarativeDialog(action) {
        const dialog = action.dialog || {};
        const fields = dialog.fields || [];
        const advanced = fields.filter(field => field.attributes?.$advanced);
        const steps = Array.isArray(dialog.steps) ? dialog.steps : [];
        const basicFields = fields.filter(field => !field.attributes?.$advanced);
        const progress = !steps.length ? '' : '<ol class="dialog-stepper" aria-label="Progress">' + steps.map((step, index) =>
            '<li data-step-indicator><span class="step-icon">' + iconSvg(index === 0 ? 'cube' : 'package') +
                '</span><span><small>Step ' + (index + 1) + '</small><strong>' + esc(step) + '</strong></span></li>').join('') + '</ol>';
        const body = (steps.length ? progress + steps.map((step, index) =>
            '<section class="dialog-step" data-dialog-step="' + index + '"' + (index ? ' hidden' : '') +
                '><h3 class="dialog-step-heading" tabindex="-1">' + esc(step) + '</h3>' +
                fieldGrid(basicFields.filter(field => Number(field.attributes?.$step || 0) === index), dialog.columns || 2, false) +
                '</section>').join('') : fieldGrid(basicFields, dialog.columns || 2, false)) +
            (advanced.length ? advancedPopup('Advanced options', fieldGrid(advanced, dialog.columns || 2)) : '');
        const form = openEditorDialog(dialog.title, body, dialog.submitLabel, async (form, element) => {
            try {
                const payload = {...(action.payload || {})};
                for (const control of form.elements) {
                    if (!control.name || isDisabled(control) || (control.type === 'radio' && !control.checked)) continue;
                    payload[control.name] = fieldInputValue(control);
                }
                if (!action.endpoint) {
                    element.close();
                    notice('Dialog submitted.', 'success');
                    return;
                }
                const result = await request(apiUrl(activeId, action.endpoint), {
                    method: action.method || 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)
                });
                element.close();
                await openModule(activeId, result.editorQuery || activeQuery, 'replace');
                notice(result.message || 'Saved.', 'success');
            } catch (error) {
                showFormFeedback(form, error.message);
            }
        });
        if (activeId === 'items' && action.endpoint === 'create') {
            form.classList.add('new-item-dialog');
            if (!action.payload?.['copy-from']) bindNewItemPackDefault(form);
        }
        if (steps.length) setupDialogSteps(form, steps, dialog.submitLabel);
    }

    function bindNewItemPackDefault(form) {
        const itemName = form.elements.namedItem('name');
        const packName = form.elements.namedItem('pack-name');
        const destination = form.elements.namedItem('project');
        if (!itemName || !packName) return;
        let manuallyEdited = !!packName.value;
        packName.addEventListener('input', () => { manuallyEdited = true; });
        const applyDefault = () => {
            if (manuallyEdited || isDisabled(packName) || destination && destination.value !== 'new') return;
            const name = itemName.value.trim();
            packName.value = packName.maxLength < 0 ? name : name.slice(0,packName.maxLength);
        };
        itemName.addEventListener('blur',applyDefault);
        destination?.addEventListener('change',applyDefault);
        applyDefault();
    }

    function renderViewResult(result, definition) {
        const values = Array.isArray(result?.[definition.items]) ? result[definition.items] : [];
        if (!values.length) return '<span class="muted">' + esc(definition.empty || 'No results.') + '</span>';
        return values.map(value => '<div class="sim-drop"><span>' + esc(value?.[definition.label] ?? '') +
            '</span><strong>' + esc(value?.[definition.value] ?? '') + '</strong></div>').join('');
    }

    async function dispatchViewRequest(action, payload, refresh = true, form = null) {
        if (!action || !action.endpoint) return;
        if (action.confirmation && !window.confirm(action.confirmation)) return;
        const itemMutation = activeId === 'items' && ['save','delete','potion-effect'].includes(action.endpoint);
        const inPlaceItemSave = itemMutation && action.endpoint === 'save' && form?.id === 'item-form' &&
            !!activeData?.state?.itemDraft;
        const sequence = viewLoadSequence;
        let lease = null;
        pendingViewWrites++;
        try {
            setStatus('Working…');
            if (itemMutation) lease = await ensureItemLease(itemKey(payload?.id));
            if (sequence !== viewLoadSequence) return;
            const result = await request(apiUrl(activeId, action.endpoint), {
                method: action.method || 'POST', headers: {'Content-Type': 'application/json', ...leaseHeaders(lease)},
                body: JSON.stringify(payload || {})
            });
            if (lease && itemLease === lease) itemLease = null;
            if (sequence !== viewLoadSequence) return;
            if (action.result?.target) {
                const target = q('#' + action.result.target);
                if (target) target.innerHTML = renderViewResult(result, action.result);
            }
            if (inPlaceItemSave && typeof result.revision === 'string') {
                acceptItemSave(form,result,payload);
                return true;
            }
            if (refresh && action.result?.refresh !== false) {
                if (inPlaceItemSave) { clearItemDraft(); viewDraftDirty = false; }
                await openModule(activeId, result.editorQuery || action.result?.query || activeQuery, 'replace');
            }
            if (form && isSaveAction(action)) notice(result.message || 'Saved.', 'success');
            else if (result.message) notice(result.message);
            setStatus('Ready');
            return true;
        } catch (error) {
            if (sequence !== viewLoadSequence) return;
            if (lease && itemLease === lease && !viewDraftDirty) {
                itemLease = null;
                releaseItemLease(lease);
            }
            if (/conflict|changed elsewhere|revision/i.test(error.message || ''))
                draftConflictNotice(error.message + ' Your unsaved edits are still preserved.');
            else if (form && [400, 422].includes(error.status)) showFormFeedback(form, error.message);
            else notice(error.message, 'error');
            setStatus('Needs attention', true);
        } finally { pendingViewWrites--; }
    }

    function acceptItemSave(form,result,payload) {
        clearItemDraft();
        viewDraftDirty = false;
        lastWarnedView = null;
        itemDraftConflict = null;
        clearViewToasts();
        activeData.state.itemDraft.revision = result.revision;
        itemLeaseState().status = 'available';
        // The server releases the lease on save. Keep the next request's
        // revision current without replacing the existing Blockly instance.
        for (const action of viewActions.values()) {
            if (itemKey(action.payload?.id) === itemLeaseState().id && Object.hasOwn(action.payload,'revision'))
                action.payload.revision = result.revision;
        }
        for (const input of form.elements) {
            if (!input.name || (input.type === 'radio' && !input.checked)) continue;
            try { form.initialValues?.set(input.name,JSON.stringify(fieldInputValue(input))); }
            catch { /* Leave any non-submittable controls out of the baseline. */ }
        }
        form.draftBase = captureItemFields(form);
        itemAwaitingSavedView = result.revision;
        if (typeof payload.fields?.name === 'string' && payload.fields.name.trim())
            q('#pageTitle').textContent = payload.fields.name.trim();
        notice('Saved.', 'success');
        setStatus('Ready');
    }

    function collectViewFormFields(form, baseline = form.initialValues, syncRules = true) {
        const entries = [...form.elements].filter(element => element.name && !isDisabled(element) &&
            (element.type !== 'radio' || element.checked)).map(element => {
                const value = fieldInputValue(element, syncRules);
                return {name:element.name, value, group:element.dataset.saveGroup,
                    changed: baseline?.get(element.name) !== JSON.stringify(value)};
            });
        if (!baseline) return Object.fromEntries(entries.map(entry => [entry.name, entry.value]));
        const changedGroups = new Set(entries.filter(entry => entry.group && entry.changed).map(entry => entry.group));
        return Object.fromEntries(entries.filter(entry => entry.changed || changedGroups.has(entry.group))
            .map(entry => [entry.name, entry.value]));
    }

    function isSaveAction(action) {
        return action?.type === 'request' &&
            [action.id, action.endpoint].some(value => /^save(?:$|[-_])/i.test(value || ''));
    }

    function captureSaveValues(form) {
        const values = new Map();
        for (const element of form.elements) {
            if (!element.name || (element.type === 'radio' && !element.checked)) continue;
            try { values.set(element.name, JSON.stringify(fieldInputValue(element, false))); }
            catch { /* Invalid fields can still be submitted for validation. */ }
        }
        return values;
    }

    function hasSaveChanges(form) {
        if (viewDraftDirty && form.querySelector('[data-rules-error]:not(:disabled)')) return true;
        if (form.dataset.submitState === 'true' &&
            savedSubmitState !== JSON.stringify(activeData?.state || {})) return true;
        const baseline = form.initialValues || form.saveBaseline;
        if (!baseline) return true;
        try { return Object.keys(collectViewFormFields(form, baseline, false)).length > 0; }
        catch { return true; }
    }

    function updateSaveButtons(form) {
        if (!form?.saveButtons?.length || form.dataset.saving === 'true') return;
        const blocked = form.id === 'item-form' && (!viewDraftDirty || itemLeaseState()?.status === 'held' ||
            acquiringItemLease?.sequence === viewLoadSequence || !!itemDraftConflict);
        const disabled = blocked || !hasSaveChanges(form);
        for (const button of form.saveButtons) button.disabled = disabled;
    }

    async function dispatchViewForm(form, action) {
        if (!action || action.type === 'display' || form.dataset.saving === 'true' ||
            form.querySelector('.advanced-dialog[open]') ||
            (isSaveAction(action) && !hasSaveChanges(form)) || !validateVisibleForm(form) ||
            (form.id === 'item-form' && (!viewDraftDirty || itemDraftConflict || itemLeaseState()?.status === 'held'))) return;
        form.dataset.saving = 'true';
        if (form.id === 'item-form') form.inert = true;
        const buttons = [...form.querySelectorAll('button[type="submit"]:not(:disabled)')];
        buttons.forEach(button => button.disabled = true);
        form.querySelector(':scope > .form-feedback').hidden = true;
        try {
            let payload;
            if (form.dataset.submitState === 'true') {
                payload = {...(action.payload || {}), ...clone(activeData?.state || {})};
                for (const element of form.elements) {
                    if (!element.name || !element.dataset.stateBound || isDisabled(element)) continue;
                    setPath(payload, element.name, fieldInputValue(element));
                }
            } else {
                const fields = collectViewFormFields(form);
                if (form.initialValues && !Object.keys(fields).length) {
                    notice('Already saved.');
                    return;
                }
                payload = {...(action.payload || {})};
                if (form.dataset.payloadField) payload[form.dataset.payloadField] = fields;
                else Object.assign(payload, fields);
            }
            const snapshot = isSaveAction(action) ? captureSaveValues(form) : null;
            const state = form.dataset.submitState === 'true' ? JSON.stringify(activeData?.state || {}) : null;
            const saved = await dispatchViewRequest(action, payload, action.result?.refresh !== false, form);
            if (saved && form.isConnected && snapshot && form.id !== 'item-form') {
                if (form.initialValues) form.initialValues = snapshot;
                else form.saveBaseline = snapshot;
                if (state !== null) savedSubmitState = state;
            }
        } catch (error) { showFormFeedback(form, error.message); }
        finally {
            form.dataset.saving = 'false';
            if (form.id === 'item-form') form.inert = false;
            buttons.forEach(button => button.disabled = false);
            if (form.isConnected) updateSaveButtons(form);
            renderItemLeaseBanner();
        }
    }

    async function dispatchViewAction(action) {
        if (!action || action.type === 'display') return;
        if (action.type === 'navigate') {
            await openModule(activeId, action.query || {});
            return;
        }
        if (action.type === 'module') {
            const target = action.result?.module;
            if (target) await openModule(target, action.query || {});
            return;
        }
        if (action.type === 'starter-picker') {
            openStarterPicker(action);
            return;
        }
        if (action.type === 'dialog') {
            if (action.confirmation && !window.confirm(action.confirmation)) return;
            openDeclarativeDialog(action);
            return;
        }
        if (action.type === 'request') await dispatchViewRequest(action, action.payload || {});
    }

    function renderTabs(properties) {
        const tabs = Array.isArray(properties.tabs) ? properties.tabs : (Array.isArray(properties.items) ? properties.items : []);
        return '<div class="tabs component-tabs" role="tablist">' + tabs.map(tab => {
            const active = Boolean(tab.active) || tab.id === properties.active;
            const key = tab.action ? registerViewAction(tab.action) : '';
            return '<button class="tab' + (active ? ' active' : '') + '" type="button" role="tab" aria-selected="' +
                (active ? 'true' : 'false') + '"' + (key ? ' data-view-action="' + esc(key) + '"' : '') + '>' + esc(tab.label) + '</button>';
        }).join('') + '</div>';
    }

    function renderTreeNode(node) {
        const children = Array.isArray(node.children) ? node.children : [];
        const actionKey = registerViewAction(node.action);
        const expanded = Boolean(node.expanded);
        const searchText = [node.label, node.description].join(' ').toLowerCase();
        return '<div class="tree-node" data-tree-node data-search-text="' + esc(searchText) + '"><div class="tree-row">' +
            (children.length ? '<button class="tree-toggle" type="button" data-tree-toggle aria-expanded="' + (expanded ? 'true' : 'false') +
                '" aria-label="' + (expanded ? 'Collapse ' : 'Expand ') + esc(node.label) + '">' +
                '<svg class="ui-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="m9 18 6-6-6-6"></path></svg></button>' :
                '<span class="tree-toggle-placeholder" aria-hidden="true"></span>') +
            '<button class="tree-link" type="button" data-view-action="' + esc(actionKey) + '"><span class="tree-link-main"><strong>' +
            esc(node.label) + '</strong>' + (node.description ? '<small>' + esc(node.description) + '</small>' : '') +
            '</span>' + viewBadges(node.badges) + '</button></div>' +
            (children.length ? '<div class="tree-children" data-tree-children data-default-expanded="' + (expanded ? 'true' : 'false') + '"' +
                (expanded ? '' : ' hidden') + '>' + children.map(renderTreeNode).join('') + '</div>' : '') + '</div>';
    }

    function renderTree(properties) {
        const nodes = Array.isArray(properties.nodes) ? properties.nodes : [];
        const search = properties.searchable ? '<input class="webview-list-search tree-search" type="search" placeholder="Search ' +
            esc(properties.label || 'items') + '" data-tree-search>' : '';
        return '<section class="webview-tree">' + (properties.label ? '<span class="component-label">' + esc(properties.label) + '</span>' : '') +
            search + '<div class="tree-list">' + (nodes.length ? nodes.map(renderTreeNode).join('') :
                '<div class="empty">' + esc(properties.empty || 'No entries.') + '</div>') + '</div></section>';
    }

    function dataPathAttribute(path) { return esc(JSON.stringify(path)); }

    function dataKeyLabel(value) {
        return String(value || '').replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/[-_]+/g, ' ')
            .replace(/\s+/g, ' ').trim().replace(/\b\w/g, character => character.toUpperCase());
    }

    function dataTypeOptions() {
        return '<option value="text">Text</option><option value="number">Number</option>' +
            '<option value="boolean">On / off</option><option value="object">Group</option><option value="list">List</option>';
    }

    function renderDataScalar(value, path, label, disabled, hideLabel) {
        const pathAttribute = dataPathAttribute(path);
        const labelMarkup = hideLabel ? '' : '<span>' + esc(label) + '</span>';
        if (typeof value === 'boolean') {
            return '<label class="switch-control data-editor-scalar' + (hideLabel ? ' no-title' : '') + '">' + labelMarkup +
                '<input type="checkbox" data-config-value data-config-path="' + pathAttribute + '" data-config-kind="boolean"' +
                (value ? ' checked' : '') + (disabled ? ' disabled' : '') + '><span class="switch-track" aria-hidden="true"></span></label>';
        }
        if (typeof value === 'number') {
            return '<label class="data-editor-scalar' + (hideLabel ? ' no-title' : '') + '">' + labelMarkup +
                '<input type="number" step="any" data-config-value data-config-path="' + pathAttribute + '" data-config-kind="number" value="' +
                esc(value) + '"' + (disabled ? ' disabled' : '') + '></label>';
        }
        const text = value == null ? '' : String(value);
        const common = ' data-config-value data-config-path="' + pathAttribute + '" data-config-kind="text"' + (disabled ? ' disabled' : '');
        const control = text.includes('\n') || text.length > 160
            ? '<textarea' + common + '>' + esc(text) + '</textarea>'
            : '<input type="text"' + common + ' value="' + esc(text) + '">';
        return '<label class="data-editor-scalar' + (hideLabel ? ' no-title' : '') + '">' + labelMarkup + control + '</label>';
    }

    function renderDataValue(value, path, label, depth, disabled, hideScalarLabel = false) {
        if (depth > 24) return '<div class="empty">This value is nested too deeply to display.</div>';
        if (Array.isArray(value)) {
            const rows = value.map((item, index) => '<article class="data-editor-array-item"><div class="data-editor-entry-head"><strong>Item ' +
                (index + 1) + '</strong><button class="button small danger" type="button" data-config-remove-index="' + index +
                '" data-config-path="' + dataPathAttribute(path) + '"' + (disabled ? ' disabled' : '') + '>Remove</button></div>' +
                renderDataValue(item, [...path, index], 'Item ' + (index + 1), depth + 1, disabled) + '</article>').join('');
            return '<details class="data-editor-node data-editor-list"' + (depth < 2 ? ' open' : '') + '><summary><span>' + esc(dataKeyLabel(label)) +
                '</span><small>' + value.length + ' item' + (value.length === 1 ? '' : 's') + '</small></summary><div class="data-editor-children">' +
                (rows || '<p class="muted">No items.</p>') + '<div class="data-editor-add"><label><span>Add item as</span><select data-config-add-type>' +
                dataTypeOptions() + '</select></label><button class="button small" type="button" data-config-add-index data-config-path="' +
                dataPathAttribute(path) + '"' + (disabled ? ' disabled' : '') + '>Add item</button></div></div></details>';
        }
        if (value && typeof value === 'object') {
            const entries = Object.entries(value);
            const rows = entries.map(([key, child]) => '<article class="data-editor-map-item"><div class="data-editor-entry-head">' +
                '<label class="data-editor-key"><span>Field name</span><input type="text" data-config-key data-config-parent="' +
                dataPathAttribute(path) + '" data-config-old-key="' + esc(key) + '" value="' + esc(key) + '"' +
                (disabled ? ' disabled' : '') + '></label><button class="button small danger" type="button" data-config-remove-key="' +
                esc(key) + '" data-config-path="' + dataPathAttribute(path) + '"' + (disabled ? ' disabled' : '') + '>Remove</button></div>' +
                '<div class="data-editor-map-value">' + renderDataValue(child, [...path, key], dataKeyLabel(key), depth + 1, disabled, true) + '</div></article>').join('');
            return '<details class="data-editor-node data-editor-object"' + (depth < 2 ? ' open' : '') + '><summary><span>' + esc(dataKeyLabel(label)) +
                '</span><small>' + entries.length + ' field' + (entries.length === 1 ? '' : 's') + '</small></summary><div class="data-editor-children">' +
                (rows || '<p class="muted">No fields.</p>') + '<div class="data-editor-add"><label class="data-editor-new-key"><span>New field name</span>' +
                '<input type="text" data-config-new-key placeholder="For example, enabled"></label><label><span>Field type</span><select data-config-add-type>' +
                dataTypeOptions() + '</select></label><button class="button small" type="button" data-config-add-key data-config-path="' +
                dataPathAttribute(path) + '"' + (disabled ? ' disabled' : '') + '>Add field</button></div></div></details>';
        }
        return renderDataScalar(value, path, label, disabled, hideScalarLabel);
    }

    function dataPathValue(root, path) {
        return Array.isArray(path) ? path.reduce((value, key) => value == null ||
            !Object.prototype.hasOwnProperty.call(value, key) ? undefined : value[key], root) : undefined;
    }

    function setDataPath(root, path, value) {
        if (!Array.isArray(path) || !path.length) return;
        let parent = root;
        for (let index = 0; index < path.length - 1; index++) {
            if (parent == null) return;
            parent = parent[path[index]];
        }
        if (parent == null || typeof parent !== 'object') return;
        const key = path[path.length - 1];
        if (Array.isArray(parent)) parent[key] = value;
        else Object.defineProperty(parent, key, {value, writable: true, enumerable: true, configurable: true});
    }

    function defaultDataValue(type) {
        if (type === 'number') return 0;
        if (type === 'boolean') return false;
        if (type === 'object') return {};
        if (type === 'list') return [];
        return '';
    }

    function renderDataEditor(properties, disabled) {
        const path = properties.path || 'data';
        const data = getPath(activeData?.state, path);
        return '<section class="webview-data-editor" style="--data-editor-columns:' + boundedColumns(properties.columns || 2) + '">' +
            renderDataValue(data, path.split('.'), properties.label || 'Configuration', 0, disabled || !activeData?.writable) + '</section>';
    }

    function renderDeclarativeComponent(component, context = {}) {
        const type = component.type;
        const properties = component.properties || {};
        const stateBound = Boolean(context.stateBound);
        if (type === 'advanced') {
            const title = properties.title || 'Advanced options';
            const contents = (properties.children || []).map(child => renderDeclarativeComponent(child, context)).join('');
            return properties.inline ? '<details class="card advanced-inline"><summary>' + iconSvg('chevron') +
                '<span>' + esc(title) + '</span></summary><div class="advanced-inline-body">' + contents + '</div></details>' :
                advancedPopup(title, contents);
        }
        if (type === 'starters') {
            return '<div class="starter-grid">' + (properties.starters || []).map(starter =>
                starterCard(starter, 'data-view-action="' + esc(registerViewAction(starter.action)) + '"')
            ).join('') + '</div>';
        }
        if (type === 'panel') {
            const children = Array.isArray(properties.children) ? properties.children.map(child => renderDeclarativeComponent(child, context)).join('') : '';
            const actions = Array.isArray(properties.actions) ? properties.actions.map(viewActionButton).join('') : '';
            return '<section class="card webview-panel"><div class="document-head"><div>' +
                (properties.title ? '<h3>' + esc(properties.title) + '</h3>' : '') +
                (properties.description ? '<p>' + esc(properties.description) + '</p>' : '') + '</div>' +
                (properties.meta ? '<small class="muted">' + esc(properties.meta) + '</small>' : '') + '</div>' +
                '<div class="webview-grid" style="--webview-columns:' + boundedColumns(properties.columns) + '">' + children + '</div>' +
                (actions ? '<div class="card-actions">' + actions + '</div>' : '') + '</section>';
        }
        if (type === 'cards') {
            const items = Array.isArray(properties.items) ? properties.items : [];
            if (!items.length) return '<div class="empty">' + esc(properties.empty || 'Nothing found.') + '</div>';
            const query = properties.searchPlaceholder;
            return (query ? '<div class="searchable-cards"><label><span class="field-title">' + esc(query) +
                '</span><input type="search" placeholder="Try an item name" data-list-search></label>' : '') +
                '<div class="webview-card-grid webview-grid" data-search-list style="--webview-columns:' + boundedColumns(properties.columns) + '">' + items.map(item => {
                const actionKey = item.action ? registerViewAction(item.action) : '';
                return '<article class="card webview-card" data-search-text="' +
                    esc([item.title, item.description, ...(item.badges || []).map(badge => badge.label)].join(' ')) + '"' + (actionKey ? ' tabindex="0" role="button" data-view-action="' + esc(actionKey) + '"' : '') + '>' +
                    '<div class="webview-card-icon" aria-hidden="true">' + iconSvg(item.icon || 'cube') + '</div><div class="webview-card-main">' +
                    '<div class="webview-card-title"><h3>' + esc(item.title) + '</h3></div>' +
                    (item.description ? '<p class="webview-card-description">' + esc(item.description) + '</p>' : '') +
                    '<div class="webview-card-meta">' + viewBadges(item.badges) + '</div></div></article>';
            }).join('') + '</div>' + (query ? '<p class="muted" data-no-search-results role="status" hidden>No matching items.</p></div>' : '');
        }
        if (type === 'subview') {
            const key = registerViewAction(properties.back);
            const title = properties.title && properties.title !== activeData?.title ? '<h2>' + esc(properties.title) + '</h2>' : '';
            return '<div class="subview-head"><button class="button subview-back" type="button" data-view-action="' + esc(key) + '">← ' +
                esc(properties.back?.label || 'Back') + '</button>' + title + '</div>';
        }
        if (type === 'fields') return fieldGrid(properties.fields, properties.columns || 2, stateBound, context.disabled);
        if (type === 'data-editor') return renderDataEditor(properties, context.disabled);
        if (type === 'form') {
            const formId = properties.id || 'webview-form-' + (++viewActionSequence);
            const actions = Array.isArray(properties.actions) ? properties.actions : [];
            const formDisabled = !activeData?.writable && actions.length === 0;
            const nested = Array.isArray(properties.children) ? properties.children.map(child =>
                renderDeclarativeComponent(child, {stateBound: properties.submitState || stateBound, disabled: formDisabled || context.disabled})).join('') : '';
            const footer = (properties.footer || []).map(child => renderDeclarativeComponent(child, {
                stateBound: properties.submitState || stateBound, disabled: formDisabled || context.disabled
            })).join('');
            const secondary = (properties.secondaryActions || []).map(action => viewActionButton(action, '', false)).join('');
            return '<form novalidate class="component-form" id="' + esc(formId) + '" data-view-form="true" data-submit-state="' +
                (properties.submitState ? 'true' : 'false') + '" data-payload-field="' + esc(properties.payloadField || '') + '"' +
                (properties.changedFieldsOnly ? ' data-changed-fields-only' : '') + '>' +
                fieldGrid(properties.fields, properties.columns || 2, properties.submitState || stateBound, formDisabled || context.disabled) + nested +
                '<div class="form-feedback" role="alert" tabindex="-1" hidden></div>' +
                (actions.length || footer || secondary ? '<div class="card-actions' +
                    (footer || secondary ? ' editor-form-actions' : '') + '">' +
                    (footer || secondary ? '<div class="editor-form-secondary">' + footer + secondary + '</div>' : '') + actions.map(action => {
                    const key = registerViewAction(action);
                    return '<button class="button' + (action.variant === 'primary' ? ' primary' : '') + '" type="submit" data-view-form-action="' +
                        esc(key) + '">' + esc(action.label) + '</button>';
                }).join('') + '</div>' : '') +
                (properties.resultId ? '<div id="' + esc(properties.resultId) + '" class="sim-result"></div>' : '') + '</form>';
        }
        if (type === 'repeater') {
            const values = getPath(activeData?.state, properties.path);
            const items = Array.isArray(values) ? values : [];
            const rows = items.map((item, index) => {
                return '<article class="card webview-repeater-item"><div class="document-head"><strong>' + esc(properties.itemLabel || 'Item') + ' ' + (index + 1) +
                    '</strong><div class="card-actions">' + (properties.reorderable ?
                    '<button class="button small" type="button" data-repeater="up" data-path="' + esc(properties.path) + '" data-index="' + index + '" aria-label="Move up">↑</button>' +
                    '<button class="button small" type="button" data-repeater="down" data-path="' + esc(properties.path) + '" data-index="' + index + '" aria-label="Move down">↓</button>' : '') +
                    '<button class="button small danger" type="button" data-repeater="remove" data-path="' + esc(properties.path) + '" data-index="' + index + '">Remove</button>' +
                    '</div></div>' + fieldGrid(properties.fields?.map(field => ({...field,
                        name: properties.path + '.' + index + '.' + field.name, value: getPath(item, field.name)})), properties.columns || 2, stateBound, context.disabled) + '</article>';
            }).join('');
            return '<section class="webview-repeater"><div class="document-head"><h4>' + esc(properties.title || '') + '</h4>' +
                '<button class="button small" type="button" data-repeater="add" data-path="' + esc(properties.path) + '" data-default="' +
                esc(JSON.stringify(properties.defaultItem || {})) + '">' + esc(properties.addLabel || 'Add item') + '</button></div>' +
                (rows || '<p class="muted">No entries.</p>') + '</section>';
        }
        if (type === 'tabs') return renderTabs(properties);
        if (type === 'tree') return renderTree(properties);
        if (type === 'list') {
            const items = Array.isArray(properties.items) ? properties.items : [];
            const search = properties.searchable ? '<input class="webview-list-search" type="search" placeholder="' + esc(properties.searchPlaceholder || 'Search') + '" data-list-search>' : '';
            const list = items.map(item => {
                const actionKey = item.action ? registerViewAction(item.action) : '';
                return actionKey ? '<button class="list-button" type="button" data-view-action="' + esc(actionKey) + '" data-search-text="' +
                    esc((item.title || '') + ' ' + (item.description || '')) + '"><strong>' + esc(item.title || '') + '</strong><small>' +
                    esc(item.description || '') + '</small>' + viewBadges(item.badges) + '</button>' :
                    '<div class="list-button" data-search-text="' + esc((item.title || '') + ' ' + (item.description || '')) + '"><strong>' +
                    esc(item.title || '') + '</strong><small>' + esc(item.description || '') + '</small>' + viewBadges(item.badges) + '</div>';
            }).join('');
            return '<div class="webview-list">' + (properties.label ? '<span class="component-label">' + esc(properties.label) + '</span>' : '') +
                search + '<div class="list" data-search-list>' + (list || '<div class="empty">' + esc(properties.empty || 'Nothing found.') + '</div>') +
                '</div></div>';
        }
        if (type === 'table') {
            const columns = Array.isArray(properties.columns) ? properties.columns : [];
            const rows = Array.isArray(properties.rows) ? properties.rows : [];
            return '<div class="table-wrap">' + (properties.label ? '<span class="component-label">' + esc(properties.label) + '</span>' : '') +
                '<table class="data-table"><thead><tr>' + columns.map(column => '<th>' + esc(column.label || column.key || '') + '</th>').join('') +
                '</tr></thead><tbody>' + rows.map(row => '<tr>' + columns.map(column => '<td>' + esc(row[column.key] ?? '') + '</td>').join('') +
                '</tr>').join('') + '</tbody></table></div>';
        }
        if (type === 'validation') {
            const errors = Array.isArray(properties.errors) ? properties.errors : [];
            return errors.length ? '<div><h4>Validation issues</h4><ul class="errors webview-validation-list">' + errors.map(formatValidationError).join('') + '</ul></div>' :
                '<p class="muted">' + esc(properties.empty || 'No validation issues found.') + '</p>';
        }
        if (type === 'meta') {
            const dependencies = Array.isArray(properties.dependencies) && properties.dependencies.length ?
                '<div><dt>Dependencies</dt><dd>' + esc(properties.dependencies.join(', ')) + '</dd></div>' : '';
            const resource = properties.resourcePackRebuildRequired ? '<div><dt>Resource pack</dt><dd>Rebuild required after changes.</dd></div>' : '';
            return dependencies || resource ? '<dl class="webview-metadata">' + dependencies + resource + '</dl>' : '';
        }
        if (type === 'document-picker') {
            const selectId = 'view-document-picker-' + (++viewActionSequence);
            const options = Array.isArray(properties.options) ? properties.options : [];
            return '<div class="card-actions"><select id="' + selectId + '"><option value="">Choose a file</option>' +
                options.map(option => '<option value="' + esc(option.value) + '">' + esc(option.label) + '</option>').join('') +
                '</select><button class="button small primary" type="button" data-view-document="' + esc(selectId) + '" data-view-document-module="' +
                esc(properties.module || activeId) + '" data-view-document-pack="' + esc(properties.pack || '') + '">Open editor</button></div>';
        }
        if (type === 'rules') {
            const rules = Array.isArray(properties.rules) ? properties.rules : [];
            return '<div class="table-summary">' + (rules.length ? rules.map(rule => '<div class="rule-summary"><div class="rule-summary-head"><strong>' +
                esc(rule.drops || 'No drops') + '</strong><span class="tiny">' + esc(rule.operation || 'Drop') + '</span></div><div><span class="rule-condition-label">When</span> ' +
                esc(rule.conditions || 'Always') + '</div></div>').join('') : '<div class="empty">No rules.</div>') + '</div>';
        }
        if (type === 'notice') return '<div class="notice show">' + esc(properties.text || '') + '</div>';
        if (type === 'loading') return loading(properties.text || 'Loading…');
        if (type === 'empty') return '<div class="empty">' + esc(properties.text || 'Nothing found.') + '</div>';
        return '';
    }

    function renderDeclarativeView(view) {
        viewActionSequence = 0;
        viewActions.clear();
        q('#pageTitle').textContent = view.title || moduleInfo()?.title || 'STEMCraft Editor';
        renderNav();
        const topbarActions = Array.isArray(view.topbarActions) ? view.topbarActions : [];
        const back = activeId === 'items' && topbarActions.find(action => action.id === 'back-to-items');
        const backSlot = q('#topbarBack');
        backSlot.hidden = !back;
        backSlot.innerHTML = back ? '<button class="icon-button topbar-back" type="button" aria-label="' + esc(back.label) +
            '" title="' + esc(back.label) + '" data-view-action="' + esc(registerViewAction(back)) + '">' +
            iconSvg('arrow-left') + '</button>' : '';
        q('#topbarActions').innerHTML = topbarActions.filter(action => action !== back)
            .map(action => viewActionButton(action, 'topbar-action')).join('');
        const leaseBanner = view.state?.itemLease
            ? '<div class="card item-edit-status" data-item-lease-banner><span role="status" data-item-lease-message></span>' +
                '<button class="button" type="button" data-item-edit-cancel hidden>Discard changes</button></div>' : '';
        const workspace = q('#workspace');
        const disclosureRecord = view.state?.itemLease?.id || '';
        const openDisclosures = new Set(workspace.dataset.disclosureRecord === disclosureRecord
            ? [...workspace.querySelectorAll('details.advanced-inline[open]')].map(node => node.querySelector('summary')?.textContent.trim())
            : []);
        workspace.dataset.disclosureRecord = disclosureRecord;
        workspace.innerHTML = '<div class="stack">' + leaseBanner + (view.components || []).map(component => renderDeclarativeComponent(component)).join('') + '</div>';
        document.querySelectorAll('#workspace details.advanced-inline').forEach(node => {
            if (openDisclosures.has(node.querySelector('summary')?.textContent.trim())) node.open = true;
        });
        bindDeclarativeActions();
        renderItemLeaseBanner();
    }

    function bindDeclarativeActions() {
        document.querySelectorAll('#moduleNav [data-view-action], #topbarBack [data-view-action], #topbarActions [data-view-action], #workspace [data-view-action]').forEach(element => {
            const action = viewActions.get(element.dataset.viewAction);
            element.onclick = event => {
                event.stopPropagation();
                if (element.closest('#moduleNav')) closeMobileSidebar();
                dispatchViewAction(action);
            };
            element.onkeydown = event => {
                if ((event.key === 'Enter' || event.key === ' ') && element.getAttribute('role') === 'button') {
                    event.preventDefault(); element.click();
                }
            };
        });
        q('#workspace').querySelectorAll('[data-view-document]').forEach(button => button.onclick = () => {
            const select = q('#' + button.dataset.viewDocument);
            const file = select?.value || '';
            if (!file) return notice('Choose a file first.', 'warning');
            const module = button.dataset.viewDocumentModule;
            const query = {pack: button.dataset.viewDocumentPack, file};
            if (module === activeId && activeQuery.table) query.table = activeQuery.table;
            openModule(module, query);
        });
        q('#workspace').querySelectorAll('[data-view-form]').forEach(form => {
            bindFormControls(form);
            form.saveButtons = [...form.querySelectorAll('[data-view-form-action]')].filter(button =>
                isSaveAction(viewActions.get(button.dataset.viewFormAction)));
            if (form.hasAttribute('data-changed-fields-only')) form.initialValues = captureSaveValues(form);
            else if (form.saveButtons.length) form.saveBaseline = captureSaveValues(form);
            updateSaveButtons(form);
            if (form.id === 'item-form' && activeData.writable && activeData.state?.itemDraft &&
                !form.querySelector('[data-rule-draft-unavailable]')) form.draftBase = captureItemFields(form);
            form.onsubmit = event => {
            event.preventDefault();
            const submitter = event.submitter || form.querySelector('[data-view-form-action]');
                dispatchViewForm(form, viewActions.get(submitter?.dataset.viewFormAction));
            };
        });
        q('#workspace').querySelectorAll('[data-field-link-module]').forEach(button => button.onclick = () => {
            const field = button.closest('.webview-field');
            const input = field?.querySelector('input[name],select[name],textarea[name]');
            let value = input?.value?.trim();
            if (!value) return notice('Choose or enter a linked record first.', 'warning');
            const prefix = button.dataset.fieldLinkPrefix || '';
            if (prefix === '*:') {
                if (!value.includes(':') || value.toLowerCase().startsWith('minecraft:'))
                    return notice('Choose a custom item first.', 'warning');
                value = value.slice(value.indexOf(':') + 1);
            } else if (prefix) {
                if (!value.startsWith(prefix)) return notice('Choose a linked record first.', 'warning');
                value = value.slice(prefix.length);
            }
            let query = {};
            try { query = JSON.parse(button.dataset.fieldLinkQuery || '{}'); } catch (ignored) { }
            query[button.dataset.fieldLinkParameter] = value;
            const params = new URLSearchParams({module: button.dataset.fieldLinkModule, ...query});
            window.open(base + '?' + params.toString(), '_blank', 'noopener,noreferrer');
        });
        q('#workspace').querySelectorAll('[data-field-link-module]').forEach(button => {
            const input = button.closest('.webview-field')?.querySelector('input[name],select[name],textarea[name]');
            const update = () => {
                const value = input?.value?.trim() || '';
                const prefix = button.dataset.fieldLinkPrefix || '';
                button.hidden = prefix === '*:'
                    ? (!value.includes(':') || value.toLowerCase().startsWith('minecraft:'))
                    : prefix ? !value.startsWith(prefix) : !value;
            };
            input?.addEventListener('input', update);
            input?.addEventListener('change', update);
            update();
        });
        q('#workspace').querySelectorAll('[data-choice-search-input]').forEach(input => input.oninput = () => {
            const term = input.value.trim().toLowerCase();
            input.parentElement.querySelectorAll('[data-choice-search]').forEach(choice => {
                choice.hidden = !choice.dataset.choiceSearch.includes(term);
            });
        });
        q('#workspace').querySelectorAll('[data-choice-value]').forEach(input => input.onchange = () => {
            const amount = input.closest('.choice-row')?.querySelector('[data-choice-amount]');
            if (amount) amount.disabled = !input.checked;
            const group = input.closest('.webview-field')?.querySelector('[data-checkbox-group]');
            if (group) updateDraftField(group);
        });
        q('#workspace').querySelectorAll('[data-choice-amount]').forEach(input => {
            const update = () => {
                const group = input.closest('.webview-field')?.querySelector('[data-checkbox-group]');
                if (group) updateDraftField(group);
            };
            input.addEventListener('input', update);
            input.addEventListener('change', update);
        });
        q('#workspace').querySelectorAll('[data-multi-value]').forEach(input => input.onchange = () => {
            const group = input.closest('.webview-field')?.querySelector('[data-multiselect-group]');
            if (group) updateDraftField(group);
        });
        q('#workspace').querySelectorAll('[data-repeater]').forEach(button => button.onclick = () => {
            const path = button.dataset.path;
            const list = getPath(activeData?.state, path);
            if (!Array.isArray(list)) return;
            const index = Number(button.dataset.index);
            if (button.dataset.repeater === 'add') list.push(JSON.parse(button.dataset.default || '{}'));
            if (button.dataset.repeater === 'remove') list.splice(index, 1);
            if (button.dataset.repeater === 'up' && index > 0) [list[index - 1], list[index]] = [list[index], list[index - 1]];
            if (button.dataset.repeater === 'down' && index < list.length - 1) [list[index + 1], list[index]] = [list[index], list[index + 1]];
            viewDraftDirty = true;
            renderModule();
        });
        q('#workspace').querySelectorAll('[data-config-remove-key]').forEach(button => button.onclick = () => {
            const object = dataPathValue(activeData?.state, JSON.parse(button.dataset.configPath || '[]'));
            if (!object || typeof object !== 'object' || Array.isArray(object)) return;
            delete object[button.dataset.configRemoveKey];
            viewDraftDirty = true;
            renderModule();
        });
        q('#workspace').querySelectorAll('[data-config-remove-index]').forEach(button => button.onclick = () => {
            const list = dataPathValue(activeData?.state, JSON.parse(button.dataset.configPath || '[]'));
            if (!Array.isArray(list)) return;
            list.splice(Number(button.dataset.configRemoveIndex), 1);
            viewDraftDirty = true;
            renderModule();
        });
        q('#workspace').querySelectorAll('[data-config-add-key]').forEach(button => button.onclick = () => {
            const object = dataPathValue(activeData?.state, JSON.parse(button.dataset.configPath || '[]'));
            const controls = button.closest('.data-editor-add');
            const key = controls?.querySelector('[data-config-new-key]')?.value ?? '';
            if (!object || typeof object !== 'object' || Array.isArray(object)) return;
            if (!key.trim()) return notice('Enter a field name first.', 'warning');
            if (Object.prototype.hasOwnProperty.call(object, key)) return notice('That field already exists.', 'warning');
            const type = controls.querySelector('[data-config-add-type]')?.value || 'text';
            Object.defineProperty(object, key, {value: defaultDataValue(type), writable: true, enumerable: true, configurable: true});
            viewDraftDirty = true;
            renderModule();
        });
        q('#workspace').querySelectorAll('[data-config-add-index]').forEach(button => button.onclick = () => {
            const list = dataPathValue(activeData?.state, JSON.parse(button.dataset.configPath || '[]'));
            if (!Array.isArray(list)) return;
            const type = button.closest('.data-editor-add')?.querySelector('[data-config-add-type]')?.value || 'text';
            list.push(defaultDataValue(type));
            viewDraftDirty = true;
            renderModule();
        });
        q('#workspace').querySelectorAll('[data-list-search]').forEach(input => input.oninput = () => {
            const container = input.closest('.searchable-cards') || input.parentElement;
            const list = container.querySelector('[data-search-list]');
            const term = input.value.trim().toLowerCase();
            let visible = 0;
            list?.querySelectorAll('[data-search-text]').forEach(item => {
                item.hidden = !item.dataset.searchText.toLowerCase().includes(term);
                if (!item.hidden) visible++;
            });
            const empty = container.querySelector('[data-no-search-results]');
            if (empty) empty.hidden = visible > 0;
        });
        q('#workspace').querySelectorAll('[data-tree-toggle]').forEach(button => button.onclick = () => {
            const children = button.closest('[data-tree-node]')?.querySelector(':scope > [data-tree-children]');
            if (!children) return;
            children.hidden = !children.hidden;
            button.setAttribute('aria-expanded', String(!children.hidden));
        });
        q('#workspace').querySelectorAll('[data-tree-search]').forEach(input => input.oninput = () => {
            const term = input.value.trim().toLowerCase();
            const list = input.parentElement.querySelector('.tree-list');
            const filter = node => {
                const ownMatch = !term || node.dataset.searchText.includes(term);
                const children = node.querySelector(':scope > [data-tree-children]');
                const childNodes = children ? [...children.querySelectorAll(':scope > [data-tree-node]')] : [];
                const childMatches = childNodes.map(filter).some(Boolean);
                const matches = ownMatch || childMatches;
                node.hidden = !matches;
                if (children && term && childMatches) {
                    children.hidden = false;
                    node.querySelector(':scope > .tree-row [data-tree-toggle]')?.setAttribute('aria-expanded', 'true');
                } else if (children && !term) {
                    const expanded = children.dataset.defaultExpanded === 'true';
                    children.hidden = !expanded;
                    node.querySelector(':scope > .tree-row [data-tree-toggle]')?.setAttribute('aria-expanded', String(expanded));
                }
                return matches;
            };
            list?.querySelectorAll(':scope > [data-tree-node]').forEach(filter);
        });
        const workspace = q('#workspace');
        workspace.oninput = event => updateDraftField(event.target);
        workspace.addEventListener('stemcraft:script-edit', markScriptDraft);
        workspace.onchange = event => {
            updateDraftField(event.target);
            if (event.target.matches('[data-config-key]')) renameDataKey(event.target);
        };
    }

    function markScriptDraft() {
        viewDraftDirty = true;
        q('#workspace').querySelectorAll('[data-view-form]').forEach(updateSaveButtons);
        const state = itemLeaseState();
        if (!state || !activeData.writable) return;
        scheduleItemDraft();
        if (itemDraftConflict) return;
        if (state.status === 'available') {
            const sequence = viewLoadSequence;
            ensureItemLease(state.id).catch(error => {
                if (sequence === viewLoadSequence && state.status !== 'held') notice(error.message, 'error');
            });
        }
        renderItemLeaseBanner();
    }

    function updateDraftField(element) {
        if (element?.hasAttribute('data-config-value') && activeData?.state) {
            try {
                const path = JSON.parse(element.dataset.configPath || '[]');
                const kind = element.dataset.configKind;
                const value = kind === 'boolean' ? element.checked : kind === 'number'
                    ? (element.value === '' ? null : Number(element.value)) : element.value;
                setDataPath(activeData.state, path, value);
                markScriptDraft();
            } catch (error) { notice(error.message, 'error'); }
            return;
        }
        if (!element || !element.name || isDisabled(element) || !element.closest('[data-view-form]')) return;
        if (!element.dataset.stateBound || !activeData?.state) {
            if (!['submit', 'button'].includes(element.type)) markScriptDraft();
            return;
        }
        try {
            setPath(activeData.state, element.name, fieldInputValue(element));
            markScriptDraft();
        } catch (error) { notice(error.message, 'error'); }
    }

    function renameDataKey(input) {
        const parent = dataPathValue(activeData?.state, JSON.parse(input.dataset.configParent || '[]'));
        const previous = input.dataset.configOldKey || '';
        const next = input.value;
        if (!parent || typeof parent !== 'object' || Array.isArray(parent) || !Object.prototype.hasOwnProperty.call(parent, previous)) return;
        if (!next.trim()) { input.value = previous; return notice('Field names cannot be blank.', 'warning'); }
        if (next === previous) return;
        if (Object.prototype.hasOwnProperty.call(parent, next)) {
            input.value = previous;
            return notice('That field already exists.', 'warning');
        }
        Object.defineProperty(parent, next, {value: parent[previous], writable: true, enumerable: true, configurable: true});
        delete parent[previous];
        viewDraftDirty = true;
        renderModule();
    }

    function viewSignature(data) {
        return JSON.stringify(data, (key, value) => key === 'itemLease' && value?.id ? {id:value.id} :
            value && typeof value === 'object' && !Array.isArray(value)
                ? Object.fromEntries(Object.keys(value).sort().map(key => [key, value[key]])) : value);
    }

    function editorInteractionInProgress() {
        return pendingViewWrites > 0 || !!q('dialog[open], [data-saving="true"]') ||
            [...q('#workspace').querySelectorAll('[data-rule-list] input')].some(input => input.ruleIsDragging?.());
    }

    async function checkConfigChanges() {
        if (document.hidden || configCheckInFlight || !activeData || editorInteractionInProgress()) return;
        configCheckInFlight = true;
        const sequence = viewLoadSequence;
        try {
            await checkItemLease(sequence);
            if (sequence !== viewLoadSequence || (itemLease?.lost && viewDraftDirty)) return;
            const {revision} = await request(base + '/api/revision', {cache:'no-store'});
            if (sequence !== viewLoadSequence || revision === configRevision || editorInteractionInProgress()) return;
            const data = await loadModuleData(activeId, activeQuery);
            if (sequence !== viewLoadSequence || editorInteractionInProgress()) return;
            const signature = viewSignature(data);
            configRevision = revision;
            if (itemAwaitingSavedView !== null) {
                const savedRevision = itemAwaitingSavedView;
                itemAwaitingSavedView = null;
                if (data.state?.itemDraft?.revision === savedRevision && data.writable) {
                    savedViewSignature = signature;
                    q('#pageTitle').textContent = data.title || q('#pageTitle').textContent;
                    return;
                }
            }
            if (signature === savedViewSignature) return;
            if (viewDraftDirty) {
                if (signature !== lastWarnedView) {
                    lastWarnedView = signature;
                    draftConflictNotice('This page changed elsewhere. Your unsaved edits are still here.');
                }
                return;
            }
            savedViewSignature = signature;
            activeData = data;
            savedSubmitState = JSON.stringify(data.state || {});
            renderModule();
        } catch { /* A brief disconnect must not clear or replace the editor. */ }
        finally { configCheckInFlight = false; }
    }

    async function boot() {
        try {
            modules = await request(base + '/api/modules');
            if (!modules.length) throw new Error('No editors are available for this link.');
            window.addEventListener('popstate', () => {
                const {id, query} = readEditorRoute();
                openModule(id, query, 'none');
            });
            const {id, query} = readEditorRoute();
            const live = document.body.dataset.editorPreview !== "true";
            if (live) {
                try { ({revision:configRevision} = await request(base + '/api/revision', {cache:'no-store'})); }
                catch { /* Try again after the initial view opens. */ }
            }
            await openModule(id, query, 'replace');
            if (live) {
                window.setInterval(checkConfigChanges, 2000);
                window.setInterval(renewActiveItemLease, 5000);
                document.addEventListener('visibilitychange', () => {
                    renewActiveItemLease();
                    checkConfigChanges();
                });
            }
        } catch (error) {
            q('#workspace').innerHTML = '<div class="empty">' + esc(error.message) + '</div>';
            notice(error.message, 'error');
            setStatus('Could not start', true);
        }
    }

    boot();
})();
