// Browser-owned launcher: it remains usable even when the virtual display has no content.
export function createDesktopApps({ document, send, t, changed, beforeOpen, canOpen = () => true }) {
  const $ = id => document.getElementById(id);
  const dialog = $('desktop-apps-dialog'), grid = $('desktop-apps-list'), search = $('desktop-apps-search');
  const buttons = [$('desktop-apps'), $('desktop-apps-right')];
  let state = null, apps = [], request = null, timer = null, sequence = 0, autoShown = false, error = '';
  function render() {
    for (const button of buttons) button.hidden = !state;
    $('desktop-idle').hidden = !state?.idle;
    $('desktop-apps-description').textContent = state?.idle ? t('web_desktop_idle') : '';
    $('desktop-apps-message').textContent = error || (request?.action === 'list' ? t('web_desktop_loading') :
      request?.action === 'launch' || state?.switching ? t('web_desktop_launching') : '');
    const busy = !!request || state?.switching === true;
    $('desktop-apps-reopen').hidden = !state?.selected;
    $('desktop-apps-reopen').disabled = busy || !state;
    $('desktop-apps-refresh').disabled = busy || !state;
    for (const button of grid.querySelectorAll('button')) button.disabled = busy || !state;
    grid.setAttribute('aria-busy', String(busy));
  }
  function renderList() {
    const query = search.value.trim().toLocaleLowerCase();
    const filtered = apps.filter(app => `${app.label} ${app.packageName}`.toLocaleLowerCase().includes(query));
    grid.replaceChildren();
    for (const app of filtered) {
      const button = document.createElement('button'); button.type = 'button'; button.className = 'desktop-app';
      const name = document.createElement('strong'); name.textContent = app.label;
      const detail = document.createElement('small'); detail.textContent = app.packageName;
      button.append(name, detail); button.addEventListener('click', () => requestAction('launch', app.component));
      grid.append(button);
    }
    $('desktop-apps-empty').hidden = filtered.length > 0 || request?.action === 'list';
    render();
  }
  function clearRequest() { clearTimeout(timer); timer = null; request = null; }
  function requestAction(action, component) {
    if (!state || request || state.switching) return;
    const requestId = String(++sequence), generation = state.generation;
    if (!send({ type: 'desktop-action', requestId, generation, action, ...(component ? { component } : {}) })) return;
    request = { requestId, generation, action }; error = '';
    timer = setTimeout(() => {
      clearRequest(); error = t(action === 'list' ? 'web_desktop_load_failed' : 'web_desktop_launch_failed'); renderList();
    }, 10000);
    renderList();
  }
  function open() {
    if (!state || dialog.open || !canOpen()) return;
    beforeOpen(); search.value = ''; error = '';
    dialog.showModal(); renderList(); changed();
    if (!request) requestAction('list');
  }
  function reset() {
    state = null; apps = []; autoShown = false; error = ''; clearRequest();
    if (dialog.open) dialog.close();
    renderList(); changed();
  }
  for (const button of [...buttons, $('desktop-idle-open')]) button.addEventListener('click', open);
  $('desktop-apps-close').addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', changed);
  $('desktop-apps-refresh').addEventListener('click', () => requestAction('list'));
  $('desktop-apps-reopen').addEventListener('click', () => requestAction('launch', state?.selected));
  search.addEventListener('input', renderList);
  return {
    get open() { return dialog.open; },
    get idle() { return state?.idle === true; },
    status(next) {
      if (!next || !Number.isSafeInteger(next.generation)) { if (state) reset(); return; }
      if (state && state.generation !== next.generation) reset();
      state = next;
      if (!next.idle) autoShown = false;
      render();
      if (next.idle && !autoShown && canOpen()) { autoShown = true; open(); }
    },
    receive(data) {
      if (data.type !== 'desktop-action-result') return false;
      if (!request || data.requestId !== request.requestId || data.generation !== state?.generation) return true;
      const action = request.action; clearRequest();
      if (data.result === 'listed' && action === 'list') {
        apps = Array.isArray(data.apps) ? data.apps.filter(app => typeof app.component === 'string' &&
          typeof app.label === 'string' && typeof app.packageName === 'string') : [];
      } else if (data.result === 'launched' && action === 'launch') {
        state = { ...state, idle: false, switching: false }; autoShown = false; dialog.close(); send({ type: 'ping' });
      } else error = t(action === 'list' ? 'web_desktop_load_failed' : 'web_desktop_launch_failed');
      renderList(); changed(); return true;
    },
    reset,
  };
}
