'use strict';
const $ = id => document.getElementById(id);
const base = location.pathname.endsWith('/') ? location.pathname : location.pathname + '/';
const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const KEY = 'timewar.session';
let cat = null, ws = null, session = null, st = null, sel = null, mapEra = null, selAgent = null; // sel = {nation, era}

fetch(base + 'api/cards').then(r => r.json()).then(c => { cat = c; init(); });

function show(which) { for (const id of ['start', 'lobby', 'game']) $(id).hidden = id !== which; }
function toast(msg) { const t = $('toast'); t.textContent = msg; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => t.hidden = true, 3500); }

async function api(path, body) {
  const r = await fetch(base + 'api/' + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}) });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.error || 'That did not work.');
  return j;
}

function init() {
  $('rulesBtn').onclick = () => $('rules').hidden = false;
  $('rulesClose').onclick = () => $('rules').hidden = true;
  const code = new URLSearchParams(location.search).get('code');
  if (code) $('code').value = code;
  fetch(base + 'api/me').then(r => r.json()).then(m => {
    if (m.name) { $('name').value = m.name; $('name').readOnly = true; $('loggedIn').hidden = false; $('loggedIn').textContent = 'Playing as ' + m.name + ' (your account name).'; }
    else $('name').value = localStorage.getItem('timewar.name') || '';
  });
  $('create').onclick = () => enter(api('rooms', { name: $('name').value }));
  $('join').onclick = () => enter(api('rooms/' + $('code').value.trim().toUpperCase() + '/join', { name: $('name').value }));
  $('startGame').onclick = () => send({ type: 'start' });
  $('addBot').onclick = () => send({ type: 'addBot' });
  $('leave').onclick = () => { localStorage.removeItem(KEY); if (ws) ws.close(); session = null; show('start'); };
  $('copyLink').onclick = () => navigator.clipboard?.writeText(location.origin + base + '?code=' + session.code).then(() => toast('Invite link copied.'));
  const saved = localStorage.getItem(KEY);
  if (saved) { session = JSON.parse(saved); connect(); } else show('start');
}

function enter(p) {
  p.then(j => { localStorage.setItem('timewar.name', $('name').value); session = j; localStorage.setItem(KEY, JSON.stringify(j)); connect(); }).catch(e => toast(e.message));
}

function connect() {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  ws = new WebSocket(proto + '//' + location.host + base + 'ws?code=' + encodeURIComponent(session.code) + '&token=' + encodeURIComponent(session.token));
  ws.onmessage = e => {
    const m = JSON.parse(e.data);
    if (m.kind === 'gone') { localStorage.removeItem(KEY); session = null; toast(m.message); show('start'); }
    else if (m.kind === 'error') toast(m.message);
    else if (m.kind === 'state') { st = m; render(); }
  };
  ws.onclose = () => { if (session) setTimeout(() => { if (session) connect(); }, 1500); };
}
function send(o) { if (ws && ws.readyState === 1) ws.send(JSON.stringify(o)); }

function render() {
  if (!st.game) return renderLobby();
  show('game');
  renderGame();
}

function renderLobby() {
  show('lobby');
  $('lobbyCode').textContent = st.room.code;
  $('lobbyPlayers').innerHTML = st.room.players.map(p => `<li><span class="dot ${p.connected ? '' : 'off'}"></span>${esc(p.name)} ${p.host ? '<span class="tag">host</span>' : ''}${p.bot ? '<span class="tag">bot</span>' : ''}</li>`).join('');
  const host = st.seat === 0;
  $('startGame').hidden = !host;
  $('addBot').hidden = !host;
  $('addBot').disabled = st.room.players.length >= 4;
  $('startGame').disabled = st.room.players.length < 2;
  $('lobbyNote').textContent = host ? 'Share the code. You need 2 to 4 players; add a bot to play alone.' : 'Waiting for the host to start the game.';
  $('status').innerHTML = '';
}

const nat = id => cat.nations.find(n => n.id === id);
const evCard = id => cat.events.find(e => e.id === id);
const pCard = id => cat.cards.find(c => c.id === id);
const goalCard = id => cat.goals.find(g => g.id === id);

function renderGame() {
  const g = st.game, me = st.seat, mine = g.current === me && g.phase === 'TURN';
  const who = n => `<span class="sw p${n}"></span>${esc(g.players[n].name)}`;
  $('status').innerHTML = `<span>Round <b>${g.round}</b>/${g.maxRounds}</span><span>${g.phase === 'FINISHED' ? 'Game over' : mine ? '<span class="turn">Your turn</span>' : 'Turn: ' + who(g.current)}</span><span>Points needed <b>${g.targetPoints}</b></span>`;
  // banner: the world event of this turn
  const d = g.draw;
  let b = '';
  if (g.phase === 'FINISHED') b = `<div class="ev">${esc(g.winner)}</div>`;
  else if (d) { const ev = evCard(d.event); b = `<div><div class="muted small">World event</div><div class="ev">${esc(ev.name)}</div></div><div><b>${esc(nat(d.nation).name)}</b> · ${esc(cat.eras[d.era])}<div class="small muted">${esc(ev.text)}</div></div>`; }
  $('banner').className = 'banner' + (g.phase === 'FINISHED' ? ' won' : '');
  $('banner').innerHTML = b;
  // board
  $('board').innerHTML = cat.nations.map(n => {
    const rows = [0, 1, 2].map(e => {
      const c = g.cells[n.id][e];
      const pips = [];
      for (let i = 0; i < c.neutral; i++) pips.push('n');
      c.own.forEach((v, p) => { for (let i = 0; i < v; i++) pips.push('p' + p); });
      while (pips.length < 6) pips.push('');
      const ag = g.agents.filter(a => a.at === n.id && a.era === e).map(a => `<span class="ag p${a.owner} ${a.acted ? 'acted' : ''}" title="${esc(g.players[a.owner].name)}"></span>`).join('');
      const place = g.places.filter(p => p.nation === n.id && p.era === e).map(p => `<span class="tag" title="${esc(pCard(p.card).text)}">${esc(pCard(p.card).name)}</span>`).join('');
      const isTarget = d && d.nation === n.id && d.era === e && g.phase !== 'FINISHED';
      const isSel = sel && sel.nation === n.id && sel.era === e;
      return `<div class="cell e${e} ${isSel ? 'sel' : ''} ${isTarget ? 'target' : ''}" data-n="${n.id}" data-e="${e}"><span class="era">${cat.eras[e]}</span><span class="pow">${pips.map(p => `<span class="pip ${p}"></span>`).join('')}</span><span class="agents">${ag}</span>${place}</div>`;
    }).join('');
    return `<div class="nation"><div class="art" style="background-image:url(img/${n.id}.jpg)"><span>${esc(n.name)}</span><small>${esc(n.continent)}</small></div>${rows}</div>`;
  }).join('');
  document.querySelectorAll('.cell').forEach(c => c.onclick = () => { sel = { nation: c.dataset.n, era: +c.dataset.e }; mapEra = sel.era; selAgent = null; renderGame(); });
  renderMap(g, me, mine);
  renderDetail(g, me, mine);
  renderMe(g, me, mine);
  $('players').innerHTML = '<h3>Players</h3>' + g.players.map((p, i) => `<div class="agrow"><span class="sw p${i}"></span><b>${esc(p.name)}</b> ${g.current === i && g.phase === 'TURN' ? '<span class="tag">turn</span>' : ''}<div class="small muted">${p.points} points · ${p.gold} gold · ${p.agents} agents · ${p.hand} cards${p.goalsDone != null ? ' · goals ' + p.goalsDone + '/3' : ''}</div></div>`).join('') +
    (g.persons.length ? '<div class="small" style="margin-top:.4rem">In play: ' + g.persons.map(p => esc(pCard(p.card).name) + ' (' + esc(g.players[p.owner].name) + ')').join(', ') + '</div>' : '');
  $('log').innerHTML = g.log.slice().reverse().map(l => `<div>${esc(l)}</div>`).join('');
}

function renderDetail(g, me, mine) {
  if (!sel) { $('detail').innerHTML = '<h3>Battlefield</h3><p class="muted small">Click a battlefield to act on it.</p>'; return; }
  const n = nat(sel.nation), c = g.cells[sel.nation][sel.era];
  const power = (c.neutral ? `nation ${c.neutral}` : '') + c.own.map((v, p) => v ? `, ${esc(g.players[p].name)} ${v}` : '').join('');
  const here = g.agents.filter(a => a.at === sel.nation && a.era === sel.era);
  let h = `<h3>${esc(n.name)} · ${cat.eras[sel.era]}</h3><div class="small">Power ${c.neutral + c.own.reduce((a, b) => a + b, 0)}/6: ${power.replace(/^, /, '') || 'none'}</div>`;
  h += `<div class="small muted">Borders: ${c.adjacent.map(a => esc(nat(a).name)).join(', ') || 'none'}</div>`;
  const reserve = g.players[me].reserve[sel.era];
  if (mine) {
    h += `<div class="row"><button id="place" ${reserve ? '' : 'disabled'}>Place a ${cat.eras[sel.era]} agent here (${reserve} in reserve)</button></div>`;
    for (const a of here.filter(x => x.owner === me)) {
      const opts = ['<option value="neutral">the nation</option>'].concat(g.players.map((p, i) => i === me || !c.own[i] ? '' : `<option value="${i}">${esc(p.name)}</option>`)).join('');
      const adj = g.cells[a.at][a.era].adjacent.map(x => `<option value="${x}">${esc(nat(x).name)}</option>`).join('');
      h += `<div class="agrow"><span class="ag p${me}"></span> Agent ${a.acted ? '<span class="muted small">(has acted)</span>' : ''}<div class="row">
        <button data-act="gather" data-agent="${a.id}" ${a.acted ? 'disabled' : ''}>Gather power</button>
        <button data-act="remove" data-agent="${a.id}" ${a.acted ? 'disabled' : ''}>Remove power of</button><select id="rm${a.id}">${opts}</select></div>
        <div class="row"><button data-act="move" data-agent="${a.id}" ${a.acted ? 'disabled' : ''}>Move to</button><select id="mv${a.id}">${adj}</select></div></div>`;
    }
  }
  $('detail').innerHTML = h;
  const pl = $('place');
  if (pl) pl.onclick = () => send({ type: 'place', era: sel.era, nation: sel.nation });
  $('detail').querySelectorAll('button[data-act]').forEach(btn => btn.onclick = () => {
    const id = +btn.dataset.agent, t = btn.dataset.act;
    if (t === 'gather') send({ type: 'gather', agent: id });
    if (t === 'remove') send({ type: 'remove', agent: id, target: $('rm' + id).value });
    if (t === 'move') send({ type: 'move', agent: id, nation: $('mv' + id).value });
  });
}

function renderMe(g, me, mine) {
  const p = g.players[me], m = g.me;
  const cost = p.buyCost;
  let h = `<h3>You: ${esc(p.name)}</h3><div>${p.gold} gold · ${p.points} points · ${p.agents} agents</div>
    <div class="small muted">Reserve: ${cat.eras.map((e, i) => e + ' ' + p.reserve[i]).join(' · ')}</div>`;
  if (mine) {
    h += `<div class="row"><span class="small">Buy an agent (${cost} gold):</span>${cat.eras.map((e, i) => `<button class="tiny" data-buy="${i}" ${p.gold < cost ? 'disabled' : ''}>${e}</button>`).join('')}</div>`;
    h += `<div class="row"><button id="end" class="primary">End turn</button></div>`;
  }
  h += '<h3 style="margin-top:.6rem">Your cards</h3>' + (m.hand.length ? m.hand.map(id => {
    const c = pCard(id);
    return `<div class="hcard"><b>${esc(c.name)}</b> <span class="muted small">${esc(c.type)} · ${c.cost} gold</span><div class="small">${esc(c.text)}</div>${mine ? `<button class="tiny" data-play="${id}" ${p.gold < c.cost ? 'disabled' : ''}>Play${needs(id) ? ' on the selected ' + needs(id) : ''}</button>` : ''}</div>`;
  }).join('') : '<p class="muted small">No cards in hand.</p>');
  h += '<h3 style="margin-top:.6rem">Secret goals (2 of 3)</h3>' + m.goals.map(x => `<div class="goal ${x.done ? 'done' : ''}">${x.done ? '✓' : '○'} <b>${esc(goalCard(x.id).name)}</b><div class="small muted">${esc(goalCard(x.id).text)}</div></div>`).join('');
  if (g.allGoals) h += '<h3 style="margin-top:.6rem">All goals</h3>' + g.allGoals.map((gs, i) => `<div class="small"><b>${esc(g.players[i].name)}</b>: ${gs.map(x => esc(goalCard(x).name)).join(', ')}</div>`).join('');
  $('me').className = 'panel mine';
  $('me').innerHTML = h;
  $('me').querySelectorAll('[data-buy]').forEach(b => b.onclick = () => send({ type: 'buy', era: +b.dataset.buy }));
  const end = $('end');
  if (end) end.onclick = () => send({ type: 'end' });
  $('me').querySelectorAll('[data-play]').forEach(b => b.onclick = () => {
    const id = b.dataset.play, need = needs(id);
    if (need && !sel) return toast('Select a battlefield first.');
    send({ type: 'play', card: id, nation: sel?.nation, era: sel?.era });
  });
}
function needs(id) { return id === 'timeline' ? 'nation' : id === 'trade_centre' || id === 'holy_place' ? 'battlefield' : ''; }

// ---- the map: the nations laid out on the world, with the borders of one era at a time
const POS = {
  america: [13, 24], aztec: [11, 46], maya: [22, 62],
  england: [38, 15], viking: [51, 8], rome: [45, 33], carthage: [38, 49], greece: [57, 36],
  arabian: [62, 52], india: [75, 55], china: [86, 38], mongolian: [75, 22]
};
const ERA_COL = ['#b79b6a', '#8f7fb5', '#5fb0b0'];

function renderMap(g, me, mine) {
  const d = g.draw;
  if (mapEra == null) mapEra = sel ? sel.era : d ? d.era : 0;
  const agent = selAgent != null ? g.agents.find(a => a.id === selAgent && a.owner === me && !a.acted && a.at && g.current === me) : null;
  if (!agent) selAgent = null;
  if (agent) mapEra = agent.era;
  const era = mapEra;
  const reach = agent ? new Set(g.cells[agent.at][agent.era].adjacent) : new Set();
  // edges, once per pair
  const seen = new Set(); let edges = '';
  for (const n of cat.nations) for (const o of g.cells[n.id][era].adjacent) {
    const k = [n.id, o].sort().join('|'); if (seen.has(k)) continue; seen.add(k);
    const hot = agent && ((agent.at === n.id && reach.has(o)) || (agent.at === o && reach.has(n.id)));
    edges += `<line class="edge ${hot ? 'hot' : ''}" x1="${POS[n.id][0]}" y1="${POS[n.id][1]}" x2="${POS[o][0]}" y2="${POS[o][1]}"/>`;
  }
  let nodes = '';
  for (const n of cat.nations) {
    const [x, y] = POS[n.id], c = g.cells[n.id][era];
    const pips = []; for (let i = 0; i < c.neutral; i++) pips.push('n');
    c.own.forEach((v, p) => { for (let i = 0; i < v; i++) pips.push('p' + p); });
    while (pips.length < 6) pips.push('e');
    const pipSvg = pips.map((p, i) => `<rect class="mpip ${p}" x="${x - 4.2 + i * 1.4}" y="${y + 4.6}" width="1.2" height="1.7" rx=".25"/>`).join('');
    const ags = g.agents.filter(a => a.at === n.id && a.era === era);
    const agSvg = ags.map((a, i) => {
      const mineA = a.owner === me, ready = mineA && !a.acted && mine;
      const cx = x - (ags.length - 1) * 1.4 + i * 2.8;
      return `<circle class="ag p${a.owner} ${mineA ? 'mine' : ''} ${ready ? 'ready' : ''} ${a.acted ? 'acted' : ''} ${a.id === selAgent ? 'pick' : ''}" cx="${cx}" cy="${y - 6.6}" r="1.2" ${ready ? `data-agent="${a.id}"` : ''}><title>${esc(g.players[a.owner].name)}${a.acted ? ' (has acted)' : ready ? ' (click to move it)' : ''}</title></circle>`;
    }).join('');
    const isSel = sel && sel.nation === n.id && sel.era === era;
    const isTarget = d && d.nation === n.id && d.era === era && g.phase !== 'FINISHED';
    const total = c.neutral + c.own.reduce((a, b) => a + b, 0);
    nodes += `<g class="node ${isSel ? 'sel' : ''} ${isTarget ? 'target' : ''} ${reach.has(n.id) ? 'reach' : ''}" data-node="${n.id}">
      <circle class="ring" cx="${x}" cy="${y}" r="6" fill="none" stroke="none"/>
      <circle class="body" cx="${x}" cy="${y}" r="4.4"/>
      <text class="name" x="${x}" y="${y + .2}">${esc(n.name)}</text><text class="tot" x="${x}" y="${y + 2.6}">${total}/6</text>${pipSvg}${agSvg}</g>`;
  }
  const res = g.players[me].reserve;
  const tabs = cat.eras.map((e, i) => `<button data-era="${i}" class="${i === era ? 'on' : ''}" style="border-color:${i === era ? ERA_COL[i] : ''}">${e}${mine && res[i] ? ` <span class="small muted">(${res[i]} in reserve)</span>` : ''}</button>`).join('');
  const hint = agent ? `Agent selected: click a green nation to move it.` : mine ? 'Click one of your pulsing agents to see where it can move.' : 'The lines are the borders in this era.';
  $('mapPanel').innerHTML = `<div class="maptabs">${tabs}<span class="hint">${hint}</span></div><svg class="map" viewBox="0 0 100 72" role="img" aria-label="Map of the ${cat.eras[era]} era">${edges}${nodes}</svg>`;
  $('mapPanel').querySelectorAll('[data-era]').forEach(b => b.onclick = () => { mapEra = +b.dataset.era; selAgent = null; renderGame(); });
  $('mapPanel').querySelectorAll('[data-agent]').forEach(a => a.onclick = ev => { ev.stopPropagation(); selAgent = selAgent === +a.dataset.agent ? null : +a.dataset.agent; renderGame(); });
  $('mapPanel').querySelectorAll('[data-node]').forEach(nd => nd.onclick = () => {
    const id = nd.dataset.node;
    if (agent && reach.has(id)) { const a = selAgent; selAgent = null; send({ type: 'move', agent: a, nation: id }); return; }
    sel = { nation: id, era }; renderGame();
  });
}
