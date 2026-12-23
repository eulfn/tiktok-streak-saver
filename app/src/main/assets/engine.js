// Drives tiktok.com/messages. Injected once per run; one shared pass over the chat list serves every target.
// job:  { targets: [{ key, name, group, message }], known: { chatId: username }, paceMs, dryRun }
// post: receives { t: 'alive' | 'log' | 'learn' | 'renamed' | 'sending' | 'result' | 'done', ... }
window.feenerRun = async function (job, post) {
  const ROWS = ["[data-e2e*='dm-new-conversation-item']", "[data-e2e*='chat-list-item']", "[data-e2e*='chat-item-wrapper']"];
  const HEADER = '[data-e2e="chat-header"], [class*="ChatHeader"], [class*="chatHeader"]';
  const USERNAME = '[data-e2e="chat-uniqueid"]';
  const TITLE = '[data-e2e="dm-new-conversation-nickname"], [class*="InfoNickname"], [class*="Nickname"]';
  const COMPOSER = '[class*="DraftEditor-root"] [contenteditable="true"], div[contenteditable="true"][role="textbox"]';
  const SEND = '[data-e2e="message-send"], [data-e2e*="send"], [data-e2e*="Send"]';
  const BUBBLE = '[data-e2e="dm-new-chat-item"], [data-e2e="chat-item"], [data-e2e*="message-item"]';

  const $ = (s, root = document) => root.querySelector(s);
  const norm = (s) => (s || '').normalize('NFC').replace(/\s+/g, ' ').trim().toLowerCase();
  const squash = (s) => (s || '').replace(/\s+/g, '');
  const log = (m) => post({ t: 'log', m });
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  // Resolves with the first truthy value of test(), re-checked on every DOM change; null on timeout.
  const until = (test, ms) => new Promise((resolve) => {
    const first = test();
    if (first) return resolve(first);
    const finish = (v) => { observer.disconnect(); clearTimeout(timer); clearInterval(poll); resolve(v); };
    const poll = setInterval(() => { const v = test(); if (v) finish(v); }, 250);   // layout changes do not mutate the DOM
    const observer = new MutationObserver(() => { const v = test(); if (v) finish(v); });
    const timer = setTimeout(() => finish(test() || null), ms);
    observer.observe(document, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['class', 'href'] });
  });

  // TikTok's own object behind an element, read from React's state: the chat it belongs to or the message it shows.
  // Every use has a fallback for when TikTok changes this.
  const fiber = (el) => { const k = el && Object.keys(el).find((k) => k.startsWith('__reactFiber$') || k.startsWith('__reactInternalInstance$')); return k ? el[k] : null; };
  const model = (el, has, levels) => {
    for (let f = fiber(el), i = 0; f && i < levels; f = f.return, i++)
      for (let h = f.memoizedState; h && typeof h === 'object' && 'next' in h; h = h.next)
        for (const v of [h.memoizedState, h.memoizedState && h.memoizedState.current]) if (v && typeof v === 'object' && has(v)) return v;
    return null;
  };
  const chatOf = (el) => model(el, (v) => 'isGroupChat' in v && 'id' in v, 25);
  const messageOf = (el) => model(el, (v) => 'flightStatus' in v && 'clientId' in v, 6);

  const rows = () => {
    for (const s of ROWS) {
      const found = document.querySelectorAll(s);
      if (found.length) return [...found].sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
    }
    return [];
  };
  const titleOf = (row) => {
    const el = $(TITLE, row);
    return ((el ? el.textContent : (row.innerText || row.textContent).trim().split('\n')[0]) || '').trim();
  };
  // The conversation ID holds both accounts' permanent user IDs, so it survives nickname and username changes.
  const idOf = (row) => row.dataset.convId || titleOf(row);
  const isGroup = (row) => { const c = chatOf(row); return c ? !!c.isGroupChat : null; };   // null: unknown
  let listEl = null;
  const scroller = () => {
    if (listEl && listEl.isConnected) return listEl;
    for (let el = rows()[0]; el && el !== document.body; el = el.parentElement)
      if (el.scrollHeight > el.clientHeight + 10 && /auto|scroll|overlay/.test(getComputedStyle(el).overflowY)) return listEl = el;
    return null;   // the list is still shorter than the screen
  };
  const atEnd = () => { const l = scroller(); return !l || l.scrollTop + l.clientHeight >= l.scrollHeight - 2; };
  // True when rendered rows cover the visible part of the list, i.e. it has caught up with the last scroll.
  const settled = () => {
    const list = scroller(), all = rows();
    if (!list || !all.length) return all.length > 0;
    const box = list.getBoundingClientRect(), slack = 3 * all[0].offsetHeight;   // room for a list header or footer
    return all[0].getBoundingClientRect().top <= box.top + (list.scrollTop < 2 ? slack : 2) &&
      all.at(-1).getBoundingClientRect().bottom >= box.bottom - (atEnd() ? slack : 2);
  };
  const toTop = async () => { const l = scroller(); if (l && l.scrollTop) { l.scrollTop = 0; await until(settled, 5000); } };
  // Scrolls only as far as the last rendered row: however slow the page is, no chat can be skipped.
  const next = async (found) => {
    post({ t: 'alive' });   // a long search is not a dead page
    const last = rows().at(-1);
    if (last) last.scrollIntoView({ block: 'start', behavior: 'instant' });
    return until(() => settled() && (found() || !atEnd()), atEnd() ? 1500 : 5000);
  };
  // TikTok adds the chat list in steps for up to a minute, some chats above ones already shown and some before
  // their name. So the list counts as complete only after 5 s without growth, or 20 s if names are still missing.
  let size = 0, grew = Date.now(), nameless = false;
  const loading = () => {
    const l = scroller(), now = l ? l.scrollHeight : rows().length;
    if (now !== size) { size = now; grew = Date.now(); }
    return Date.now() - grew < (nameless ? 20000 : 5000);
  };
  const userIn = (el) => {
    const name = $(USERNAME);
    if (name) return name.textContent.trim().replace(/^@/, '').toLowerCase();
    const link = el && $('a[href*="/@"]', el);
    const m = link && link.getAttribute('href').match(/\/@([^/?#]+)/);
    return m ? decodeURIComponent(m[1]).toLowerCase() : '';
  };
  // Whether the open chat is the given one: true, false, or null when the page does not say.
  const isOpen = (id) => { const c = chatOf($(COMPOSER)) || chatOf($(HEADER)); return c ? c.id === id : null; };

  // Clicks a row and waits until that chat is showing. Returns { user, group } or null.
  const openRow = async (row, id, title, group) => {
    const want = norm(title);
    const signature = () => { const h = $(HEADER); return h ? userIn(h) + '|' + norm(h.textContent) : ''; };
    const before = signature();
    const shows = () => { const h = $(HEADER); return h && norm(h.textContent).includes(want) ? h : null; };
    row.click();
    await until(() => isOpen(id) !== null || shows(), 5000);
    let header;
    if (isOpen(id) !== null) {
      if (!(await until(() => isOpen(id) && shows(), 5000))) return null;
      header = $(HEADER);
      if (!title && !(await until(() => userIn(header) === known[id], 3000))) return null;
      if (!group) await until(() => userIn(header), 3000);
    } else if (!title) {
      return null;
    } else {
      // "Nick 1" is also part of "Nick 10", so an unchanged header only counts once it has had time to update.
      header = await until(() => signature() !== before && shows(), before.includes(want) ? 1500 : 5000) || shows();
      if (!header) return null;
    }
    const user = group ? '' : userIn(header);
    return { user, group: group === null ? !user : group };
  };

  const clear = (box) => {
    box.focus();
    document.execCommand('selectAll');
    document.execCommand('delete');
  };
  const draftEditor = (box) => {
    for (let f = fiber(box); f; f = f.return) if (f.stateNode && f.stateNode.editor && f.stateNode._onPaste) return f.stateNode;
    return null;
  };
  const type = async (box, text) => {
    if (squash(box.textContent)) clear(box);
    const editor = draftEditor(box);
    if (editor) {
      const data = new DataTransfer();
      data.setData('text/plain', text);
      editor.focus();
      editor._onPaste(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: data }));
    } else {
      box.focus();
      document.execCommand('insertText', false, text);
    }
    return until(() => squash(box.textContent) === squash(text), 2000);
  };

  const mine = (text) => [...document.querySelectorAll(BUBBLE)].filter((b) => {
    const m = messageOf(b);
    return (!m || m.isFromMe) && squash(b.textContent).includes(squash(text));
  });
  const nameOf = (bubble) => { const m = messageOf(bubble); return m ? m.clientId : bubble; };
  const stateOf = (bubble) => {
    const m = bubble && messageOf(bubble);
    if (m) return m.isFailed || m.isRejected || m.isSelfVisible ? 'failed' : m.isSucceeded || m.isReceived ? 'sent' : 'sending';
    return bubble && (/fail|error/i.test(bubble.className) || $('[class*="Fail"], [class*="fail"], [class*="Error"]', bubble)) ? 'failed' : 'unknown';
  };

  // The caller has already verified the header.
  const deliver = async (target, stillOpen) => {
    const box = await until(() => $(COMPOSER), 5000);
    if (!box) return ['error', 'Message box not found'];
    if (!(await type(box, target.message))) { clear(box); return ['error', 'Could not type the message']; }
    const button = await until(() => $(SEND, $('[data-e2e="dm-new-chatbox"]') || document), 2000);
    if (job.dryRun) { clear(box); return ['dry', button ? '' : 'Send button not found']; }
    if (!button) { clear(box); return ['error', 'Send button not found']; }
    if (!stillOpen()) { clear(box); return ['error', 'Chat changed before sending']; }
    const before = new Set(mine(target.message).map(nameOf));
    const added = () => mine(target.message).find((b) => !before.has(nameOf(b)));
    post({ t: 'sending', key: target.key });   // lets the app know not to retry if the page dies now
    button.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));   // an SVG has no click()
    // Past this point the message may be out, so nothing below may lead to a resend.
    const bubble = await until(added, 8000);
    if (!bubble) {
      // TikTok empties the box when it accepts a message, so text still in the open chat's box was never sent.
      if (box.isConnected && stillOpen() && squash(box.textContent) === squash(target.message)) { clear(box); return ['error', 'TikTok ignored the send button']; }
      return ['unconfirmed', 'TikTok did not confirm the message'];
    }
    await until(() => /sent|failed/.test(stateOf(added())), messageOf(bubble) ? 10000 : 700);
    const state = stateOf(added());
    if (state === 'failed') return ['error', 'TikTok rejected the message'];
    return state === 'sending' ? ['unconfirmed', 'TikTok did not confirm the message'] : ['sent', ''];
  };

  // ── Run ──
  if (/\/login/.test(location.pathname)) return post({ t: 'done', error: 'login' });
  const captcha = () => $('#captcha-verify-container, [class*="captcha-verify"], [class*="captcha_verify"]');
  await until(() => rows().length || captcha() || /\/login/.test(location.pathname), 25000);
  log('Chat list ready after ' + Math.round(performance.now()) + ' ms');
  if (!rows().length) return post({ t: 'done', error: captcha() ? 'captcha' : /\/login/.test(location.pathname) ? 'login' : 'nochats' });

  const known = Object.assign({}, job.known);
  const pending = new Map(job.targets.map((t) => [t.key, t]));
  const done = new Set();   // opened this run
  let lastSend = 0, opened = 0;
  const target = (test) => [...pending.values()].find(test);

  const handle = async (row, pick) => {
    const id = idOf(row), title = titleOf(row), permanent = !!row.dataset.convId;
    const t0 = Date.now();
    const chat = await openRow(row, id, title, isGroup(row));
    log('Opened chat ' + ++opened + ' in ' + (Date.now() - t0) + ' ms');
    if (!chat && !title) return early.add(id);   // looked at again once its name is there
    done.add(id);
    if (!chat) {
      log('Chat did not open in time');
      // Not the same as "not found", which turns a friend off after three runs.
      const t = pick || target((t) => t.group ? isGroup(row) !== false && norm(t.name) === norm(title) : permanent && known[id] === norm(t.name));
      if (t) { pending.delete(t.key); post({ t: 'result', key: t.key, status: 'error', error: 'Chat did not open' }); }
      return;
    }
    // A known chat ID is proof of who this is, even if the friend has changed their username since.
    let t = pick || (chat.group ? target((t) => t.group && norm(t.name) === norm(title))
      : target((t) => !t.group && permanent && known[id] === norm(t.name)) || target((t) => !t.group && norm(t.name) === chat.user));
    if (pick && !chat.group) t = null;
    if (!chat.group && known[id] !== chat.user && (chat.user || permanent && !(id in known))) {
      if (t && permanent && norm(t.name) !== chat.user) post({ t: 'renamed', key: t.key, user: chat.user });
      known[id] = chat.user;
      post({ t: 'learn', id, user: chat.user });
    }
    if (!t) return;
    await sleep(Math.max(0, lastSend + job.paceMs - Date.now()));
    const stillOpen = () => { const h = $(HEADER); return (title ? isOpen(id) !== false : isOpen(id)) && !!h && (chat.group || userIn(h) === chat.user) && norm(h.textContent).includes(norm(title)); };
    const [status, error] = stillOpen() ? await deliver(t, stillOpen) : ['error', 'Chat changed before sending'];
    lastSend = Date.now();
    pending.delete(t.key);
    post({ t: 'result', key: t.key, status, error });
  };

  // Names can take most of a minute to load. A friend's chat that is already known by its ID can be opened without:
  // openRow then insists on the exact chat ID and username.
  const early = new Set();   // tried that way without success
  const knownFriend = (row) => { const id = row.dataset.convId; return isGroup(row) === false && known[id] && !early.has(id) && target((t) => !t.group && norm(t.name) === known[id]); };

  // Goes through the list from the top, opening only rows that want(id, title, group, position) accepts.
  // Repeats while the list is still loading and needed() says it could still hold someone.
  const walk = async (needed, want) => {
    const passed = new Map();
    const unseen = () => rows().find((r) => !passed.has(idOf(r)) && (titleOf(r) || knownFriend(r)));
    for (;;) {
      await toTop();
      nameless = false;
      while (pending.size) {
        const row = unseen();
        if (row) {
          const id = idOf(row), title = titleOf(row), group = isGroup(row);
          passed.set(id, { title, group });
          if (!done.has(id) && want(id, title, group, passed.size)) await handle(row);
          if (!title && !done.has(id)) passed.delete(id);
          continue;
        }
        nameless = nameless || rows().some((r) => !titleOf(r));
        if (!(await next(unseen))) break;
      }
      if (!needed() || !loading()) return passed;
      await sleep(500);
    }
  };
  const dmPending = () => target((t) => !t.group);

  // 1: chats already known to belong to a target. 2: chats never identified.
  const identified = new Set(Object.values(known));
  const all = await walk(() => target((t) => t.group || identified.has(norm(t.name))), (id, title, group) => group !== false && target((t) => t.group && norm(t.name) === norm(title)) ||
    group !== true && target((t) => !t.group && norm(t.name) === known[id]));
  if (dmPending()) await walk(dmPending, (id, title, group) => group !== true && !(id in known));
  // 3: a target may be a known chat under a new username. shortcut: checks only the 40 most recent chats, because
  // a friend who is gone for good would otherwise make every run open hundreds.
  if (dmPending()) await walk(dmPending, (id, title, group, position) => group !== true && position <= 40);

  // Older versions accepted part of a group's name. Honour that only when it is unambiguous.
  for (const t of [...pending.values()].filter((t) => t.group)) {
    const hits = [...all].filter(([id, c]) => (c.group === null ? !known[id] : c.group) && norm(c.title).includes(norm(t.name)));
    if (hits.length > 1) {
      pending.delete(t.key);
      post({ t: 'result', key: t.key, status: 'error', error: 'Several chats match this group name; enter the full name' });
    } else if (hits.length === 1) {
      const row = () => rows().find((r) => idOf(r) === hits[0][0]);
      await toTop();
      while (!row() && await next(row));
      if (row()) await handle(row(), t);
    }
  }

  for (const t of pending.values()) post({ t: 'result', key: t.key, status: 'notfound', error: 'User not found in chat list' });
  log('Opened ' + opened + ' chats');
  post({ t: 'done', opened });
};
