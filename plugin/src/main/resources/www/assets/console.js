(() => {
    const byId = id => document.getElementById(id);
    const panel = byId('console'), output = byId('log');
    const status = byId('status'), command = byId('command');
    let timer, active = false;
    const call = async (path, body = '') => {
        const reply = await fetch('/editor/console/' + path, {
            method: 'POST', mode: 'cors', credentials: 'same-origin', cache: 'no-store',
            referrerPolicy: 'same-origin',
            headers: {'X-STEMCraft-Console-Request': '1', 'Content-Type': 'text/plain; charset=utf-8'}, body
        });
        const message = await reply.text();
        if (!reply.ok) {
            const error = new Error(message);
            error.status = reply.status;
            throw error;
        }
        return message;
    };
    const poll = async () => {
        if (!active) return;
        try {
            const lines = await call('log');
            if (!active) return;
            const first = panel.hidden;
            const atEnd = first || output.scrollHeight - output.scrollTop - output.clientHeight < 40;
            panel.hidden = false;
            if (output.textContent !== lines) {
                output.textContent = lines;
                if (atEnd) output.scrollTop = output.scrollHeight;
            }
            if (first) status.textContent = 'Connected.';
        } catch (error) {
            if (!active) return;
            status.textContent = error.message || 'Could not refresh server output.';
            if (error.status === 403 || error.status === 404) {
                active = false; panel.hidden = true; output.textContent = ''; command.value = '';
            }
        }
        if (active) timer = setTimeout(poll, 2500);
    };
    byId('run').addEventListener('submit', async event => {
        event.preventDefault();
        const button = event.target.querySelector('button');
        if (!active || button.disabled) return;
        button.disabled = true;
        try {
            status.textContent = await call('command', command.value);
            command.value = '';
        } catch (error) { status.textContent = error.message; }
        finally { button.disabled = false; command.focus(); }
    });
    window.addEventListener('pagehide', () => { active = false; clearTimeout(timer); });
    window.addEventListener('pageshow', () => {
        if (!active) { active = true; poll(); }
    });
})();
