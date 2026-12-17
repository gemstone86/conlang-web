// Dawn of Mankind — browser client. Plain JS: the server sends the whole state after every change; we redraw.
'use strict';

const API = 'api';
const RES = ['food', 'production', 'culture', 'influence', 'research'];
const RES_SHORT = { food: 'Food', production: 'Prod', culture: 'Cult', influence: 'Infl', research: 'Res' };
const $ = id => document.getElementById(id);
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

let ws = null, state = null, room = null, code = null, token = null, retry = 0, tab = 'log', gone = false;


// Music: the main theme on the start page and in the lobby, and one theme per era during the game (an era without a
// theme yet is silent). Tracks cross-fade. The browser only lets sound start after a click or key press, so it waits
// for the first one. The ♫ button turns it all off (remembered).
const THEMES = { menu: 'music/main-theme.mp3', era: [['music/prehistoric.mp3', 'music/prehistoric-2.mp3']] };      // each era: its themes, played in turn
const theme = new Audio();
theme.loop = false;
theme.volume = 0;
let themeScreen = 'start', themeFade = null, themeSrc = null;
const themeOn = () => { try { return localStorage.getItem('dawnMusic') !== 'off'; } catch (e) { return true; } };
function themeTrack() {
  if (!themeOn()) return null;
  if (themeScreen !== 'game') return THEMES.menu;       // looped by themeSync
  const list = typeof state !== 'undefined' && state && THEMES.era[state.eraIndex];
  if (!list) return null;
  if (!themeSrc || !list.includes(themeSrc)) themeNext = list[Math.floor(Math.random() * list.length)];     // a fresh era starts on a random one
  return list.includes(themeSrc) ? themeSrc : themeNext;
}
let themeNext = null;
// When an era theme ends, the next one of that era follows (the single main theme just loops).
theme.addEventListener('ended', () => {
  const list = themeScreen === 'game' && state && THEMES.era[state.eraIndex];
  if (!list) return;
  themeSrc = list[(list.indexOf(themeSrc) + 1) % list.length];
  theme.src = themeSrc;
  theme.play().catch(() => {});
});
const themeVol = () => { try { const v = parseFloat(localStorage.getItem('dawnVol')); return isNaN(v) ? 0.4 : Math.max(0, Math.min(1, v)); } catch (e) { return 0.4; } };
const slideSpeed = () => { try { const v = parseFloat(localStorage.getItem('dawnSlide')); return isNaN(v) ? 50 : Math.max(5, Math.min(100, v)); } catch (e) { return 50; } };   // percent; 50 = twice the old pace
function themeFadeTo(v, done) {
  clearInterval(themeFade);
  themeFade = setInterval(() => {
    const d = v - theme.volume;
    if (Math.abs(d) < 0.02) { theme.volume = v; clearInterval(themeFade); done && done(); } else theme.volume = Math.max(0, Math.min(1, theme.volume + Math.sign(d) * 0.02));
  }, 60);
}
function themeSync() {
  const want = themeTrack();
  const b = $('musicBtn'); if (b) b.textContent = themeOn() ? '♫ Music: on' : '♫ Music: off';
  if (want === themeSrc && (want === null || !theme.paused)) return;
  if (want === themeSrc && want !== null) { theme.play().then(() => themeFadeTo(themeVol()), () => {}); return; }
  const start = () => {
    themeSrc = want;
    theme.loop = themeScreen !== 'game';
    if (!want) { theme.pause(); return; }
    theme.src = want;
    theme.play().then(() => themeFadeTo(themeVol()), () => { themeSrc = null; });      // blocked until the first click: tried again then
  };
  if (!theme.paused && themeSrc) themeFadeTo(0, () => { theme.pause(); start(); }); else start();
}
function mainTheme(which) { themeScreen = which; themeSync(); panoSync(); }

// Lobby background: lobby/1.jpg, 2.jpg, ... (as many as exist) shown in turn, each panning slowly left to right and dissolving
// into the next, spread over the length of the main theme (darkness first, cities last); the Slide speed slider sets the pace (it runs on its own clock, so it keeps going with the music off).
const PANO_SECONDS = 236;
let panoLoaded = false, panoRaf = 0, panoStart = 0, panoPos = 0, panoLast = 0;
function panoSync() {
  const box = $('panorama'), strip = $('panoStrip');
  if (!box) return;
  const pano = themeScreen === 'lobby' || themeScreen === 'start';
  $('panoSpeedBox').hidden = !pano;
  if (!pano) { box.hidden = true; cancelAnimationFrame(panoRaf); panoRaf = 0; return; }
  if (!panoLoaded) {
    panoLoaded = true;
    (function add(n) {
      const img = new Image();
      img.alt = '';
      img.onload = () => { strip.appendChild(img); add(n + 1); };
      img.onerror = () => { if (!strip.children.length) panoLoaded = false; };
      img.src = 'lobby/' + n + '.jpg';
    })(1);
  }
  if (box.hidden) { panoPos = 0; panoLast = 0; }
  box.hidden = false;
  if (!panoRaf) panoRaf = requestAnimationFrame(panoTick);
}
function panoTick() {
  panoRaf = 0;
  const box = $('panorama'), strip = $('panoStrip');
  if (box.hidden || (themeScreen !== 'lobby' && themeScreen !== 'start')) return;
  const now = performance.now(), dt = Math.min(0.25, (now - (panoLast || now)) / 1000);
  panoLast = now;
  panoPos = (panoPos + dt * Math.max(0.2, slideSpeed() / 25)) % PANO_SECONDS;          // 50% = 2x, 100% = 4x the old pace
  const dur = PANO_SECONDS, t = panoPos;
  const p = Math.min(1, t / dur), imgs = strip.children, n = imgs.length, F = 0.05;      // F: how long a dissolve lasts (share of the song)
  const ramp = (x, a, b) => Math.max(0, Math.min(1, (x - a) / (b - a)));
  for (let i = 0; i < n; i++) {
    const s0 = i / n, e0 = (i + 1) / n;
    const fadeIn = i === 0 ? ramp(p, 0, F) : ramp(p, s0 - F / 2, s0 + F / 2);          // the first picture rises out of the dark
    const fadeOut = i === n - 1 ? 1 : 1 - ramp(p, e0 - F / 2, e0 + F / 2);
    const q = ramp(p, s0 - F / 2, e0 + F / 2);                                           // slow pan left to right inside each picture
    imgs[i].style.opacity = Math.min(fadeIn, fadeOut).toFixed(3);
    imgs[i].style.transform = 'scale(1.14) translateX(' + (-4 + 8 * q).toFixed(2) + '%)';
  }
  strip.style.opacity = t > dur - 2 ? 0.1 : 1;                                           // dips as the loop restarts
  panoRaf = requestAnimationFrame(panoTick);
}
$('musicBtn').onclick = () => { try { localStorage.setItem('dawnMusic', themeOn() ? 'off' : 'on'); } catch (e) {} themeSync(); };
$('musicVol').value = Math.round(themeVol() * 100);
$('musicVol').oninput = e => { const v = e.target.value / 100; try { localStorage.setItem('dawnVol', v); } catch (x) {} clearInterval(themeFade); if (!theme.paused) theme.volume = v; };
$('panoSpeed').value = slideSpeed();
$('panoSpeed').oninput = e => { try { localStorage.setItem('dawnSlide', e.target.value); } catch (x) {} };
const themeWake = () => { if (themeTrack() && (theme.paused || themeSrc === null)) themeSync(); };
document.addEventListener('pointerdown', themeWake);
document.addEventListener('keydown', themeWake);

// ------------------------------------------------------------------ start page

let isAdmin = false, artPos = {};
const DEFAULT_POS = '50% 50%';
function applyArtPositions() {
  let st = document.getElementById('artStyle');
  if (!st) { st = document.createElement('style'); st.id = 'artStyle'; document.head.appendChild(st); }
  st.textContent = Object.entries(artPos).map(([id, pos]) => `[style*="cards/${id}.jpg"]::before{background-position:${pos} !important}`).join('\n');
}
async function loadArtPositions() {
  try { artPos = await (await fetch(API + '/art')).json(); applyArtPositions(); } catch (e) { /* the pictures stay centred */ }
}
async function boot() {
  loadArtPositions();
  const params = new URLSearchParams(location.search);
  code = (params.get('room') || '').toUpperCase() || null;
  try {
    const me = await (await fetch(API + '/me')).json();
    if (me.admin) { isAdmin = true; $('adminLogs').hidden = false; $('adminLangRow').hidden = false; }
    if (me.name) {
      $('name').value = me.name;
      $('name').disabled = true;
      $('loggedIn').textContent = 'Playing as your account name.';
      $('loggedIn').hidden = false;
    } else {
      $('loginLink').href = '/?next=' + encodeURIComponent(location.pathname + location.search);
      $('loginHint').hidden = false;
    }
  } catch (e) { /* no login available */ }
  if (!$('name').value) $('name').value = localStorage.getItem('dawn.name') || '';
  if (code) {
    $('code').value = code;
    token = localStorage.getItem('dawn.seat.' + code);
    if (token) return connect();
  }
  show('start');
}

function show(which) {
  if (which === 'start') setTimeout(loadPublic, 0);
  for (const id of ['start', 'lobby', 'game']) $(id).hidden = id !== which;
  mainTheme(which);
  $('gameLog').hidden = which !== 'game';          // the log only exists once a game has started
}

async function post(url, body) {
  const r = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}) });
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || 'Something went wrong.');
  return data;
}

async function enter(promise) {
  try {
    const j = await promise;
    code = j.code; token = j.token;
    localStorage.setItem('dawn.seat.' + code, token);
    if (!$('name').disabled) localStorage.setItem('dawn.name', $('name').value.trim());
    history.replaceState(null, '', '?room=' + code);
    connect();
  } catch (e) { toast(e.message); }
}

$('create').onclick = () => enter(post(API + '/rooms', { name: $('name').value, language: $('newLang').value || null }));
$('join').onclick = () => {
  const c = $('code').value.trim().toUpperCase();
  if (!c) return toast('Type the room code.');
  enter(post(API + '/rooms/' + encodeURIComponent(c) + '/join', { name: $('name').value }));
};
let publicTimer = null;
async function loadPublic() {
  if (themeScreen !== 'start') return;
  try {
    const r = await fetch(API + '/rooms/public'); const d = await r.json();
    $('publicNone').hidden = d.rooms.length > 0;
    $('publicRooms').innerHTML = d.rooms.map(x => `<li><span class="grow"><b>${esc(x.host)}</b>'s room <span class="muted small">(${x.players}/${x.max} players)</span></span>
      <button class="primary tiny" data-join="${esc(x.code)}">Join</button></li>`).join('');
  } catch (e) { /* try again on the next round */ }
}
$('publicRooms').addEventListener('click', e => {
  const b = e.target.closest('[data-join]'); if (!b) return;
  enter(post(API + '/rooms/' + encodeURIComponent(b.dataset.join) + '/join', { name: $('name').value }));
});
publicTimer = setInterval(loadPublic, 4000);
$('code').addEventListener('keydown', e => { if (e.key === 'Enter') $('join').click(); });

// ------------------------------------------------------------------ connection

function connect() {
  gone = false;
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  const base = location.pathname.replace(/[^/]*$/, '');
  ws = new WebSocket(proto + '//' + location.host + base + 'ws?code=' + encodeURIComponent(code) + '&token=' + encodeURIComponent(token));
  ws.onopen = () => { retry = 0; };
  ws.onmessage = ev => {
    const m = JSON.parse(ev.data);
    if (m.kind === 'state') { retry = 0; render(m); }
    else if (m.kind === 'error') toast(m.message);
    else if (m.kind === 'kicked' || m.kind === 'gone') {
      gone = true;
      localStorage.removeItem('dawn.seat.' + code);
      toast(m.message || 'You were removed from the room.');
      history.replaceState(null, '', './');
      show('start');
    }
  };
  ws.onclose = () => {
    if (gone) return;
    $('status').innerHTML = '<span class="bad">Connection lost — reconnecting…</span>';
    setTimeout(connect, Math.min(10000, 500 * 2 ** retry++));
  };
}

function send(msg) {
  if (!ws || ws.readyState !== 1) return toast('Not connected.');
  ws.send(JSON.stringify(msg));
}

let toastTimer;
function toast(text, ok) {
  const t = $('toast');
  t.textContent = text;
  t.className = 'toast' + (ok ? ' ok' : '');
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, 4000);
}

// ------------------------------------------------------------------ render

let tipCards = [];
function tipAttr(c) { tipCards.push(c); return ` data-tipcard="${tipCards.length - 1}"`; }

// ------------------------------------------------------------------ localization
// lang/<code>.json maps card, wonder, land, building ids to names, and era ids to names (lang/en.json is the template).
let userLang = 'en', langWanted = 'en', langCode = 'en', langNames = {}, langEras = {}, enNames = {}, enEras = {}, langRegex = null, langPairs = new Map(), lastMsg = null;
try { userLang = localStorage.getItem('dawnLang') || 'en'; } catch (e) {}
langWanted = userLang;
async function loadLang(code) {
  try {
    const en = await (await fetch('lang/en.json')).json();
    enNames = en.names || {}; enEras = en.eras || {};
    const l = code === 'en' ? en : await (await fetch(`lang/${code}.json`)).json();
    langNames = l.names || {}; langEras = l.eras || {};
  } catch (e) { code = 'en'; langNames = {}; langEras = {}; }
  langCode = code;
  langPairs = new Map();
  if (code !== 'en') {
    for (const [id, en] of Object.entries(enNames)) if (langNames[id] && langNames[id] !== en) langPairs.set(en, langNames[id]);
    for (const [id, en] of Object.entries(enEras)) if (langEras[id] && langEras[id] !== en) langPairs.set(en, langEras[id]);
  }
  const keys = [...langPairs.keys()].sort((x, y) => y.length - x.length).map(k => k.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  langRegex = keys.length ? new RegExp(`(?<![\\p{L}])(?:${keys.join('|')})(?![\\p{L}])`, 'gu') : null;
}
function locText(t) { return langRegex && typeof t === 'string' ? t.replace(langRegex, x => langPairs.get(x) || x) : t; }
function localize(g) {
  if (langCode === 'en' || !g) return g;
  const eraByName = {}; for (const [id, en] of Object.entries(enEras)) eraByName[en] = langEras[id] || en;
  const walk = o => {
    if (Array.isArray(o)) { o.forEach(walk); return; }
    if (!o || typeof o !== 'object') return;
    if (typeof o.name === 'string') {
      if (typeof o.key === 'string' && langNames[o.key]) o.name = langNames[o.key];
      else if (typeof o.type === 'string' && langNames[o.type] && !('key' in o)) o.name = langNames[o.type];
      else if (typeof o.id === 'string' && langNames[o.id]) o.name = langNames[o.id];
    }
    if (typeof o.era === 'string') o.era = eraByName[o.era] || langEras[o.era] || o.era;
    for (const k of Object.keys(o)) { const v = o[k]; if (v && typeof v === 'object') walk(v); }
  };
  walk(g);
  if (typeof g.era === 'string') g.era = eraByName[g.era] || g.era;
  if (Array.isArray(g.log)) g.log = g.log.map(locText);
  (g.notices || []).forEach(n => { if (Array.isArray(n.lines)) n.lines = n.lines.map(locText); });
  return g;
}
async function setupLangSelect() {
  const sel = $('langSel');
  try {
    const list = await (await fetch('lang/languages.json')).json();
    sel.innerHTML = list.map(l => `<option value="${l.code}">${esc(l.name)}</option>`).join('');
  } catch (e) { sel.hidden = true; return; }
  sel.value = userLang;
  await loadLang(langWanted);
  sel.onchange = () => {
    userLang = sel.value;
    try { localStorage.setItem('dawnLang', userLang); } catch (e) {}
    if (lastMsg) render(JSON.parse(lastMsg));
  };
  if (lastMsg) render(JSON.parse(lastMsg));
}

function render(m) {
  lastMsg = JSON.stringify(m);
  // an admin can give a room a special language (Mundana); it overrides the player's own choice there
  const wanted = (m.room && m.room.language) || userLang;
  const sel = $('langSel');
  if (sel) { sel.disabled = !!(m.room && m.room.language); sel.title = sel.disabled ? 'This room uses its own language' : 'Language: the names of all cards, wonders, buildings and eras'; }
  if (wanted !== langWanted) {
    langWanted = wanted;
    loadLang(wanted).then(() => { if (lastMsg) render(JSON.parse(lastMsg)); });
  }
  tipCards = [];
  room = m.room;
  state = localize(m.game);
  renderChat(m.chat);
  if (!room.started) return renderLobby();
  show('game');
  // keep what people were typing in forms across redraws
  const kept = {};
  document.querySelectorAll('#game [data-keep]').forEach(el => { kept[el.dataset.keep] = el.type === 'checkbox' ? el.checked : el.value; });
  pickEnd = state.pickLeftMs > 0 ? Date.now() + state.pickLeftMs : null;
  tickPickTimer.closed = state.pickLeftMs === 0;
  clearHoverHelp();                      // a re-render replaces the hovered card, so its mouseout never comes
  renderStatus();
  renderQueue();
  renderRealm();
  renderWonders();
  renderEvents();
  renderCiv();
  markFreeSlots();
  checkPickReveal();
  checkNotices();
  checkAlerts();
  checkEraSplash();
  checkTurnDraw();
  checkLostCards();
  renderStarvation();
  renderSetup();
  renderTechs();
  renderHand();
  renderLeader();
  renderTeam();
  renderDecks();
  renderLog();
  dealAnimations();
  hostilityAnimations();
  renderOver();
  applyKeywords();
  document.querySelectorAll('#game [data-keep]').forEach(el => {
    if (el.dataset.keep in kept) { if (el.type === 'checkbox') el.checked = kept[el.dataset.keep]; else el.value = kept[el.dataset.keep]; }
  });
}

function renderLobby() {
  show('lobby');
  $('status').textContent = '';
  $('lobbyCode').textContent = room.code;
  $('lobbyPlayers').innerHTML = room.players.map(p => `<li><span class="dot ${p.connected ? '' : 'off'}"></span>${esc(p.name)}
      ${p.ai ? '<span class="chip">AI</span>' : ''}${p.seat === room.host ? '<span class="chip">host</span>' : ''}${p.seat === room.you ? '<span class="chip">you</span>' : ''}
      ${room.you === room.host && p.seat !== room.host ? `<button class="tiny danger" data-kick="${p.seat}">remove</button>` : ''}</li>`).join('');
  $('togglePublic').hidden = room.you !== room.host;
  $('togglePublic').textContent = room.public ? 'Make room private' : 'Make room public';
  $('publicNote').hidden = !room.public;
  $('publicNote').textContent = 'This room is listed on the start page for anyone to join.';
  $('startGame').hidden = room.you !== room.host;
  $('addAi').hidden = room.you !== room.host || room.players.length >= 6;
  $('lobbyNote').textContent = room.you === room.host ? 'Start when everyone is in (1–6 players). AI players make simple moves on their own.' : 'Waiting for the host to start.';
}
$('lobbyPlayers').onclick = e => { const b = e.target.closest('[data-kick]'); if (b) send({ type: 'kick', seat: +b.dataset.kick }); };
$('startGame').onclick = () => send({ type: 'start' });
$('addAi').onclick = () => send({ type: 'addAi' });
$('leave').onclick = () => {
  send({ type: 'leave' });
  gone = true;
  localStorage.removeItem('dawn.seat.' + code);
  history.replaceState(null, '', './');
  setTimeout(() => location.reload(), 200);
};
$('togglePublic').onclick = () => send({ type: 'public', public: !room.public });
$('copyLink').onclick = async () => {
  const url = location.origin + location.pathname + '?room=' + room.code;
  try { await navigator.clipboard.writeText(url); toast('Invite link copied.', true); } catch (e) { toast(url, true); }
};

const me = () => state.players[state.you];
const myTurn = () => state.phase === 'turns' && !me().done && !state.result;
const canAct = () => myTurn() && state.actionsLeft > 0;
const resList = (r, opts = {}) => RES.filter(k => (r?.[k] ?? 0) !== 0 || opts.all)
  .map(k => `<span class="res r-${k}"${opts.src ? ` data-tipsrc="${k}"` : ''}>${opts.signed && r[k] > 0 ? '+' : ''}${r[k] ?? 0}<i>${RES_SHORT[k]}</i></span>`).join('') || '<span class="muted">—</span>';
const affordable = cost => !cost || RES.every(k => (me().resources[k] || 0) >= (cost[k] || 0));

function renderCheatButton() {
  const b = $('cheatMode'), m = me();
  b.hidden = !(room && room.admin && m);
  if (!b.hidden) { b.textContent = 'Cheat mode: ' + (m.cheat ? 'ON' : 'off'); b.classList.toggle('on', !!m.cheat); }
}
$('cheatMode').onclick = () => send({ type: 'cheatMode', on: !me().cheat });
function renderStatus() {
  renderCheatButton();
  const s = state, waiting = s.players.filter(o => !o.done && !o.away).map(o => esc(o.name));
  const phase = s.result ? (s.result === 'victory' ? 'Victory' : 'Defeat')
    : s.phase === 'setup' ? 'Choosing starting lands'
    : s.phase === 'events' ? 'Events' : s.phase === 'starvation' ? 'Starvation — choosing who goes' : myTurn() ? '<span class="turn">Your turn</span>' : `You are done — waiting for ${waiting.join(', ') || 'the others'}`;
  // actions left get a box of their own, always shown, because they were hard to find
  const left = s.phase === 'turns' && !s.result ? (myTurn() ? s.actionsLeft : 0) : null;
  const actions = `<span class="al ${left === 0 ? 'zero' : ''}" data-tipactions>Actions left <b>${left == null ? '–' : left}</b></span>`;
  const you = me();
  const happy = you && you.happiness != null ? `<span class="resline" title="Each Population needs 1 happiness. Temple workers give 3 each (you start with 4). Every point you lack costs 1 more food of upkeep each round.">Happiness <b class="${you.happinessLack ? 'bad' : ''}">${you.happiness}</b>/${you.population ?? '?'} Pop${you.happinessLack ? ` <span class="bad">(+${you.happinessLack} food upkeep)</span>` : ''}</span>` : '';
  const resLine = you && you.resources ? `<span class="resline">Resources: ${resList(you.resources, { all: true })}<span class="muted small">per round</span> ${resList(you.net || you.income, { signed: true, src: true })}</span>${happy}` : '';
  themeSync();                                       // a new era brings its own theme
  $('status').innerHTML = `<span>${esc(s.era)} era (${s.eraIndex + 1}/${s.eraCount})</span>${(s.eraBoons || []).map(b => `<span class="eratile tone-${b.tone || 'neutral'}"${tipAttr(b)}>End of era: <b>${esc(b.name)}</b></span>`).join('')}<span>Round <b>${s.round}</b></span>
    <span>${phase}</span>${actions}<span>Stability <b class="${s.stability <= 3 ? 'bad' : ''}">${s.stability}</b></span>
    <span>Health <b>${s.health}</b></span><span class="${s.threat ? 'threat' : ''}" title="Enemies massing: that many cards are drawn from the enemy deck when the next invasion comes">Enemies massing <b>${s.threat}</b></span><span title="Raids and invasions draw cards from this deck and shuffle them back. Stronger cards are added by later events.">Enemy deck <b>${(s.enemyDeck || []).map(e => e.n + '×' + e.strength).join(' · ')}</b></span><span>Era deck <b>${s.eraDeck}</b></span><span>Points <b>${s.score}</b></span>
    <span class="muted small">Room ${esc(room.code)}</span>${resLine}`;
}

function cardHtml(c, extra = '', cls = '') {
  const kind = c.type === 'event' ? `event ${c.category || ''} ${c.crisis ? 'crisis' : ''}` : c.type;
  const typeLabel = c.eraTrigger || c.type === 'era_end' ? 'End of Era' : c.type === 'event' ? (c.crisis ? 'Crisis' : 'Event · ' + (c.category || ''))
    : c.type === 'great_wonder' ? `Great wonder · ${c.victoryPoints} points` : c.type === 'leader' ? 'great person' : c.type.replace('_', ' ');
  const art = c.art ? ` hasart" style="--art:url('${c.art}')` : '';
  return `<div class="cardx ${kind} ${c.tone ? 'tone-' + c.tone : ''} ${cls}${art}"${c.id != null ? ` data-cid="${c.id}"` : ''}><div class="type">${esc(typeLabel)}${c.slottable ? ' <span class="slottag" title="Its bonus works only while it sits in an upgrade slot of one of your buildings">Bonus slot</span>' : ''}</div><div class="name">${esc(c.name)}</div>
    ${c.cost ? `<div class="small">${c.type === 'great_wonder' ? 'Team cost' : 'Cost'}: ${resList(c.cost)}</div>` : ''}<div class="text">${gloss(esc(c.text))}</div>${extra}</div>`;
}

// A card flies in from where it was (a rectangle: the deck pile, a queue card, a tech card) to where it now sits.
const reducedMotion = () => matchMedia('(prefers-reduced-motion: reduce)').matches;
function flyIn(el, from, delay = 0) {
  if (!el || !from || reducedMotion()) return;
  const to = el.getBoundingClientRect();
  if (!to.width) return;
  const dx = from.left + from.width / 2 - (to.left + to.width / 2), dy = from.top + from.height / 2 - (to.top + to.height / 2);
  const sc = Math.max(.25, Math.min(1, from.width / to.width));
  el.style.position = el.style.position || 'relative';
  const anim = el.animate([
    { transform: `translate(${dx}px, ${dy}px) scale(${sc}) rotate(-8deg)`, opacity: 0, zIndex: 30 },
    { opacity: 1, offset: .2, zIndex: 30 },
    { transform: 'translate(0, 0) scale(1) rotate(0)', opacity: 1, zIndex: 30 }], { duration: 700, delay, easing: 'cubic-bezier(.2,.8,.2,1)', fill: 'backwards' });
  anim.onfinish = () => { el.style.zIndex = ''; };
}
// A hostility card drawn from the era deck is shown: it flies out of the era deck, is held up for everyone to read, then is put on the
// event deck, and the enemies-massing counter flashes. Several in a row are shown one after another.
let seenHostility = null, hostilityChain = Promise.resolve();
function hostilityAnimations() {
  const s = state, seq = s.hostilitySeq || 0;
  if (seenHostility == null || seq < seenHostility) { seenHostility = seq; return; }          // first look at the game (or a restarted one): nothing to replay
  const fresh = (s.hostilityRecent || []).filter(h => h.seq > seenHostility);
  seenHostility = seq;
  for (const h of fresh) hostilityChain = hostilityChain.then(() => showHostility(h)).catch(() => {});
}
function flashThreat() {
  document.querySelectorAll('.threat, .threat-note').forEach(el => el.animate([{ transform: 'scale(1)', filter: 'brightness(1)' }, { transform: 'scale(1.25)', filter: 'brightness(1.8)' }, { transform: 'scale(1)', filter: 'brightness(1)' }], { duration: 700, iterations: 2 }));
}
async function showHostility(h) {
  const from = pileRect(), evPile = $('eventDeckPile'), to = evPile ? evPile.getBoundingClientRect() : null;
  toast(`Hostility: ${h.card.name}. +${h.enemies} enemies massing.`);
  if (reducedMotion() || !from || !to) { flashThreat(); return; }
  const box = document.createElement('div');
  box.className = 'hostFly';
  box.innerHTML = `<div class="hostCap">⚔ HOSTILITY — +${h.enemies} enem${h.enemies === 1 ? 'y' : 'ies'} massing</div>${cardHtml(h.card)}`;
  document.body.appendChild(box);
  const w = box.offsetWidth, hgt = box.offsetHeight, cx = innerWidth / 2 - w / 2, cy = Math.max(10, innerHeight / 2 - hgt / 2);
  const at = (r, sc) => `translate(${r.left + r.width / 2 - w / 2}px, ${r.top + r.height / 2 - hgt / 2}px) scale(${sc})`;
  const mid = `translate(${cx}px, ${cy}px) scale(1.1)`;
  const opts = { fill: 'forwards' };
  await box.animate([{ transform: at(from, .25) + ' rotate(-10deg)', opacity: 0 }, { opacity: 1, offset: .25 }, { transform: mid + ' rotate(0)', opacity: 1 }], { ...opts, duration: 650, easing: 'cubic-bezier(.2,.8,.2,1)' }).finished;
  flashThreat();
  await box.animate([{ transform: mid }, { transform: mid }], { ...opts, duration: 1500 }).finished;
  await box.animate([{ transform: mid, opacity: 1 }, { transform: at(to, .25) + ' rotate(6deg)', opacity: .9, offset: .85 }, { transform: at(to, .2) + ' rotate(6deg)', opacity: 0 }], { ...opts, duration: 650, easing: 'ease-in' }).finished;
  box.remove();
  evPile.animate([{ transform: 'scale(1)' }, { transform: 'scale(1.12) rotate(2deg)', filter: 'brightness(1.6)' }, { transform: 'scale(1)' }], { duration: 400 });
}
const pileRect = () => { const p = $('eraDeckPile'); return p && p.getBoundingClientRect ? p.getBoundingClientRect() : null; };
// Cards drawn from the era deck fly out of the deck pile beside the queue: into the queue, or into your hand.
// A card you pick flies from its place in the queue to your hand; a tech put in an upgrade slot flies from its card to the slot.
let seenQueue = null, seenHand = null, queueRects = {}, techRects = {};
function dealAnimations() {
  const qs = [...document.querySelectorAll('#queuePanel .cardx[data-cid]')], hs = [...document.querySelectorAll('#handPanel .cardx[data-cid]')];
  const freshQ = qs.filter(el => seenQueue && !seenQueue.has(el.dataset.cid)), freshH = hs.filter(el => seenHand && !seenHand.has(el.dataset.cid));
  const pile = pileRect();
  freshQ.slice(0, 8).forEach((el, i) => flyIn(el, pile, i * 150));
  freshH.slice(0, 8).forEach((el, i) => flyIn(el, queueRects[el.dataset.cid] || pile, i * 150));
  if ((freshQ.length || freshH.some(el => !queueRects[el.dataset.cid])) && $('eraDeckPile') && !reducedMotion()) {
    $('eraDeckPile').animate([{ transform: 'scale(1)' }, { transform: 'scale(1.06) rotate(-2deg)' }, { transform: 'scale(1)' }], { duration: 300, iterations: Math.min(freshQ.length + freshH.length, 4) });
  }
  seenQueue = new Set(qs.map(el => el.dataset.cid));
  seenHand = new Set(hs.map(el => el.dataset.cid));
  queueRects = {};
  qs.forEach(el => { queueRects[el.dataset.cid] = el.getBoundingClientRect(); });
  // upgrade slots: a card that just arrived there flies from where its tech card was
  document.querySelectorAll('.uslot .minicard[data-key]').forEach(el => {
    const r = techRects[el.dataset.key];
    if (r && slotWatch.has(el.dataset.key)) flyIn(el, r);
  });
  slotWatch.clear();
  techRects = {};
  document.querySelectorAll('#techPanel .minicard[data-key], #bonusPanel .minicard[data-key]').forEach(el => { techRects[el.dataset.key] = el.getBoundingClientRect(); });
}
const slotWatch = new Set();
function renderQueue() {
  // the queue runs right to left: new cards come in on the right, the leftmost cards leave at the end of the round
  const s = state, leaving = s.queueRemoved, n = s.queue.length;
  const items = s.queue.map((c, i) => {
    const isLeaving = i >= n - leaving;
    const fd = c.faceDown ? '<div class="facedown" title="A face-down card lies under this event. Take the event on to get it; if the event leaves the queue untaken, the card is lost.">🂠 When you draw this card, you gain the face down card below it</div>' : '';
    const under = c.faceDown ? ' has-under' : '';
    const label = c.type === 'event' ? 'Take on' : c.type === 'great_wonder' ? 'Start building' : 'Pick';
    if (c.taken) return `<div class="cardx gap" title="Taken; the queue closes up at the end of the round"><div class="muted small">taken</div></div>`;
    if (c.type === 'era_end') return cardHtml(c, `${isLeaving ? '<div class="leave-x" title="Leaves the queue at the end of the round">✕</div>' : ''}<div class="small muted">Can't be taken.</div>`, isLeaving ? 'leaving' : '');
    const btn = `<div class="actions"><button ${canAct() && !pickClosed() ? '' : 'disabled'} data-pick="${i}">${label} (1 action)</button></div>`;
    const card = cardHtml(c, `${isLeaving ? '<div class="leave-x" title="Leaves the queue at the end of the round">✕</div>' : ''}${fd}${btn}`, (isLeaving ? 'leaving' : '') + under);
    // an event with a card under it: a real card back sticks out behind it
    return c.faceDown ? `<div class="undercard"><div class="cardback" title="When you draw this card, you gain the face down card below it."><span>?</span></div>${card}</div>` : card;
  }).reverse().join('');
  $('queuePanel').innerHTML = `<div class="queue-head"><h2>Card queue</h2><span class="muted small">At the end of the round the ${leaving} leftmost card${leaving > 1 ? 's' : ''} (dashed) leave${leaving > 1 ? '' : 's'}; events that leave are shuffled into the event deck.</span></div>
    <div class="row small" id="pickBar"><label style="margin:0">Pick time (s, 0 = no limit) <input type="number" min="0" max="3600" step="10" id="pickSecs" value="${s.pickSeconds}" data-keep="pickSecs" style="width:4.5rem"></label><button class="tiny" data-picktime>Set</button></div>
    <div class="queue-wrap${s.eraDeck <= 10 ? ' era-near' : ''}"${s.eraDeck <= 10 ? ' title="The era deck is almost empty: the era can end any moment"' : ''}><div class="queue-row">${items || '<p class="muted">The queue is empty.</p>'}</div><div class="pick-shade" id="pickShade"></div>
      <div class="piles"><div class="deckpile ${s.eraDeck ? '' : 'empty'}" id="eraDeckPile" title="The era deck: ${s.eraDeck} cards left. New cards come from here."><div class="back b3"></div><div class="back b2"></div><div class="back b1"></div><span class="dcount">${s.eraDeck}</span><span class="dlabel">Era deck</span></div>
      <div class="deckpile evpile ${s.eventDeck ? '' : 'empty'}" id="eventDeckPile" title="The current event deck: ${s.eventDeck} cards. ${s.futureEvents} will be drawn from it when the round's events begin."><div class="back b3"></div><div class="back b2"></div><div class="back b1"></div><span class="dcount">${s.eventDeck}</span><span class="dlabel">Current deck</span></div>
      <div class="deckpile evpile ${s.futureEvents ? '' : 'empty'}" id="futureDeckPile" title="The future deck: ${s.futureEvents} events face down. That many events are drawn from the current deck when the round's events begin; then the future deck is shuffled into the current deck."><div class="back b3"></div><div class="back b2"></div><div class="back b1"></div><span class="dcount">${s.futureEvents}</span><span class="dlabel">Future deck</span></div></div></div>
    <div class="queue-ends"><span>← leaves here</span><span>new cards come in here →</span></div>`;
  tickPickTimer();
}
// Taking on an event gives the face-down card under it: when it arrives in the hand, show it in a pop-up.
let pickWatch = null;
// The time to pick cards: counted down here from what the server says is left.
let pickEnd = null;
const pickClosed = () => state.pickLeftMs === 0 || (pickEnd != null && Date.now() >= pickEnd);
function tickPickTimer() {
  // the time left shows as the queue's background darkening from the right to the left
  const el = $('pickShade');
  if (!el) return;
  if (!state || state.phase !== 'turns' || state.pickLeftMs < 0) { el.style.width = '0'; el.title = ''; return; }
  const total = Math.max(1, (state.pickSeconds || 90) * 1000);
  const left = pickEnd == null ? 0 : Math.max(0, pickEnd - Date.now());
  el.style.width = (100 * (1 - Math.min(1, left / total))) + '%';
  el.title = left > 0 ? `Time to pick cards: ${Math.ceil(left / 1000)}s` : 'The queue is closed until the next round';
  if (left === 0 && !tickPickTimer.closed) { tickPickTimer.closed = true; renderQueue(); }
}
setInterval(tickPickTimer, 250);
$('queuePanel').onclick = e => {
  const pt = e.target.closest('[data-picktime]');
  if (pt) return send({ type: 'pickTime', seconds: Math.max(0, Math.round(+$('pickSecs').value || 0)) });
  const b = e.target.closest('[data-pick]'); if (!b) return;
  const card = state.queue[+b.dataset.pick];
  if (card && card.type === 'event') {
    pickWatch = { seq: me().faceDownSeq || 0, event: card.name, at: Date.now() };
  }
  send({ type: 'pick', slot: +b.dataset.pick });
};
// A big banner when an era begins (the first one too): once per era and room, click to close, or it fades by itself.
let splashTimer = null;
function checkEraSplash() {
  if (!state || !room || state.phase === 'setup' || state.era == null) return;
  const key = 'dawnEra-' + room.code;
  let seen = null;
  try { seen = sessionStorage.getItem(key); } catch (e) {}
  if (seen === String(state.eraIndex)) return;
  try { sessionStorage.setItem(key, String(state.eraIndex)); } catch (e) {}
  const first = state.eraIndex === 0;
  // the era-end event that closed the last era is shown big, and the banner stays until it is clicked
  const ended = state.eraEnded;
  const prev = first ? '' : (state.eraNames && state.eraNames[state.eraIndex - 1]) || 'previous';
  const endHtml = ended ? `<div class="splash-ends">${prev ? `The ${esc(String(prev).toLowerCase())} era ends` : 'The era ends'}</div><div class="splash-cards">${cardHtml(ended)}</div>` : '';
  $('eraSplashBox').innerHTML = `${endHtml}<div class="splash-title">${first ? 'Prehistory' : esc(state.era)}</div><div class="splash-sub">The ${esc(state.era.toLowerCase())} era begins…</div><div class="splash-hint">click to continue</div>`;
  $('eraSplash').hidden = false;
  clearTimeout(splashTimer);
  if (!ended) splashTimer = setTimeout(() => { $('eraSplash').hidden = true; }, 6000);
}
$('eraSplash').onclick = () => { $('eraSplash').hidden = true; clearTimeout(splashTimer); };
// A face-down card whose event left the queue untaken is lost: say which card it was (once per card, also after a reload).
function checkLostCards() {
  if (!room || !(state.lostCards || []).length) return;
  const key = 'dawnLost-' + room.code;
  let last = 0;
  try { last = +sessionStorage.getItem(key) || 0; } catch (e) {}
  const fresh = state.lostCards.filter(l => l.seq > last);
  if (!fresh.length) return;
  try { sessionStorage.setItem(key, String(fresh[fresh.length - 1].seq)); } catch (e) {}
  $('lostBox').innerHTML = `<h2>${fresh.length > 1 ? 'Face-down cards lost' : 'A face-down card was lost'}</h2>` + fresh.map(l =>
    `<p class="muted small">${esc(l.event)} left the queue untaken. Under it lay:</p><div class="cards">${cardHtml(l.card)}</div>`).join('') + '<div class="row"><button class="primary" data-lostok>OK</button></div>';
  $('lostModal').hidden = false;
}
$('lostModal').onclick = e => { if (e.target.closest('[data-lostok]') || e.target === $('lostModal')) $('lostModal').hidden = true; };
// The card drawn blind at the start of your turn is shown in a pop-up (once per turn, also after a reload).
function checkTurnDraw() {
  const m = me();
  if (!m || m.turnSeq == null || !room) return;
  const key = 'dawnDraw-' + room.code;
  let seen = null;
  try { seen = sessionStorage.getItem(key); } catch (e) {}
  if (seen === String(m.turnSeq)) return;
  try { sessionStorage.setItem(key, String(m.turnSeq)); } catch (e) {}
  const ev = m.turnEvents ? `<p class="muted small">${m.turnEvents} event${m.turnEvents > 1 ? 's' : ''} came up first and went face down into the future deck.</p>` : '';
  const body = m.turnDraw
    ? `<div class="cards">${cardHtml(m.turnDraw)}</div>${m.turnDraw.type === 'great_wonder' ? '<p class="muted small">A great wonder: it goes on the board for the whole tribe to build.</p>' : ''}${m.turnDraw.type === 'city_state' ? '<p class="muted small">A city state: it now waits among the unsettled territories.</p>' : ''}${m.turnDraw.type === 'leader' ? '<p class="muted small">A great person: they take over at once (or you choose, if you already have one) and leave when the era ends.</p>' : ''}`
    : '<p class="muted">The era deck is empty: nothing to draw.</p>';
  $('gotBox').innerHTML = `<h2>Round ${state.round}: your turn. You drew</h2>${ev}${body}<div class="row"><button class="primary" data-gotok>OK</button></div>`;
  $('gotModal').hidden = false;
  flyIn($('gotBox').querySelector('.cardx'), pileRect());
}
// Starvation: when food runs short and your people are in more than one place, you choose who starves.
// Start of the game: each player picks one of two lands to start with.
function renderSetup() {
  const s = state, box = $('setupBox');
  if (s.phase !== 'setup') { $('setupModal').hidden = true; return; }
  const offer = s.setupOffer || [];
  box.innerHTML = offer.length
    ? `<h2>Choose your starting land</h2><p class="muted small">Each player is offered two lands and keeps one. The realm starts with two of the chosen lands; the rest go back on top of the land deck.</p>
       <div class="catalog">${offer.map(l => `<div${l.art ? ` class="hasart" style="--art:url('${l.art}')"` : ''}><div class="nm">${esc(l.name)}</div><div>${esc(l.text)}</div><div class="actions"><button class="primary" data-land="${l.id}">Start here</button></div></div>`).join('')}</div>`
    : `<h2>Waiting for the others</h2><p class="muted">Still choosing: ${(s.setupWaiting || []).map(esc).join(', ') || '…'}</p>`;
  $('setupModal').hidden = false;
}
$('setupModal').onclick = e => {
  const b = e.target.closest('[data-land]');
  if (b) send({ type: 'chooseLand', land: +b.dataset.land });
};
function renderStarvation() {
  const s = state, need = s.starving && s.starving[s.you];
  if (s.phase !== 'starvation' || !need) { $('starveModal').hidden = true; return; }
  if (!$('starveModal').hidden) return;                      // keep what is being chosen across redraws
  const p = me();
  const rows = [['idle', 'Idle', p.idle], ...(p.buildings || []).map(b => [b.id, b.name, b.workers])].filter(r => r[2] > 0);
  $('starveBox').innerHTML = `<h2>Not enough food</h2><p>${need} of your people ${need === 1 ? 'starves' : 'starve'}. Choose who.</p>
    <div class="column">${rows.map(([id, name, have]) => `<label class="row" style="justify-content:space-between">${esc(name)} <span class="muted small">(${have})</span>
      <input type="number" min="0" max="${Math.min(have, need)}" value="0" data-starve="${id}" style="width:4rem"></label>`).join('')}</div>
    <div class="row"><span class="small muted" id="starveSum"></span><button class="primary" id="starveOk">Confirm</button></div>`;
  $('starveModal').hidden = false;
  const upd = () => {
    const sum = [...document.querySelectorAll('[data-starve]')].reduce((t, i) => t + (+i.value || 0), 0);
    $('starveSum').textContent = `${sum} of ${need} chosen`;
    $('starveOk').disabled = sum !== need;
  };
  document.querySelectorAll('[data-starve]').forEach(i => { i.oninput = upd; });
  upd();
  $('starveOk').onclick = () => {
    const lose = {};
    document.querySelectorAll('[data-starve]').forEach(i => { if (+i.value > 0) lose[i.dataset.starve] = +i.value; });
    $('starveModal').hidden = true;
    send({ type: 'starve', lose });
  };
}

// Events that resolve at once (nobody can respond) are shown too, so they don't pass by unseen in the log.
function checkNotices() {
  if (!room || !state.notices) return;
  const key = 'dawnNotice-' + room.code;
  let last = 0, stored = null;
  try { stored = sessionStorage.getItem(key); } catch (e) {}
  if (stored == null) {                                  // first look in this tab: what already happened isn't shown again
    const top = state.notices.length ? state.notices[state.notices.length - 1].seq : 0;
    try { sessionStorage.setItem(key, String(top)); } catch (e) {}
    return;
  }
  last = +stored || 0;
  const fresh = state.notices.filter(n => n.seq > last);
  if (!fresh.length) return;
  try { sessionStorage.setItem(key, String(fresh[fresh.length - 1].seq)); } catch (e) {}
  if (!$('noticeModal').hidden) { noticeQueue.push(...fresh); return; }
  showNotices(fresh);
}
let noticeQueue = [];
function showNotices(list) {
  $('noticeBox').innerHTML = `<h2>${list.length > 1 ? 'Events' : 'An event'} struck</h2>` + list.map(n => cardHtml(n.card,
    `${n.target ? `<div class="small">Struck <b>${esc(n.target)}</b>.</div>` : ''}<div class="small">${n.lines.map(esc).join('<br>')}</div>`)).join('') + `<div class="row"><button class="primary" data-noticeok>OK</button></div>`;
  $('noticeModal').hidden = false;
}
$('noticeModal').onclick = e => {
  if (!e.target.closest('[data-noticeok]') && e.target !== $('noticeModal')) return;
  $('noticeModal').hidden = true;
  if (noticeQueue.length) { const q = noticeQueue; noticeQueue = []; showNotices(q); }
};
// Betrayal: a pop-up for the victim only.
function checkAlerts() {
  if (!room || !state.alerts) return;
  const key = 'dawnAlert-' + room.code;
  let stored = null;
  try { stored = sessionStorage.getItem(key); } catch (e) {}
  const top = state.alerts.length ? state.alerts[state.alerts.length - 1].seq : 0;
  if (stored == null) { try { sessionStorage.setItem(key, String(top)); } catch (e) {} return; }
  const fresh = state.alerts.filter(a => a.seq > (+stored || 0));
  if (!fresh.length || !$('noticeModal').hidden) return;          // shown at the next update if another pop-up is open
  try { sessionStorage.setItem(key, String(top)); } catch (e) {}
  $('noticeBox').innerHTML = `<h2 style="color:var(--err)">${fresh.map(a => esc(a.text)).join('<br>')}</h2><div class="row"><button class="primary" data-noticeok>OK</button></div>`;
  $('noticeModal').hidden = false;
}
function checkPickReveal() {
  if (!pickWatch) return;
  if (Date.now() - pickWatch.at > 5000) { pickWatch = null; return; }
  if ((me().faceDownSeq || 0) <= pickWatch.seq) return;
  const ev = pickWatch.event, c = me().faceDown;
  pickWatch = null;
  const note = !c ? '' : c.type === 'city_state' ? '<p class="muted small">A city state: it now waits among the unsettled territories.</p>' : c.type === 'great_wonder' ? '<p class="muted small">A great wonder: it goes on the board for the whole tribe to build.</p>' : c.type === 'leader' ? '<p class="muted small">A great person: they take over at once (or you choose, if you already have one).</p>' : '';
  $('gotBox').innerHTML = `<h2>The face-down card</h2><p class="muted small">You took on <b>${esc(ev)}</b> and got:</p>
    ${c ? `<div class="cards">${cardHtml(c)}</div>${note}` : '<p class="muted">The era deck was empty: nothing under it.</p>'}<div class="row"><button class="primary" data-gotok>OK</button></div>`;
  $('gotModal').hidden = false;
}
$('gotModal').onclick = e => { if (e.target.closest('[data-gotok]') || e.target === $('gotModal')) $('gotModal').hidden = true; };

const slotText = slots => Object.entries(slots || {}).map(([b, n]) => `+${n} ${b}`).join(', ');

let landCardFn;                       // the land card drawing of renderRealm, also used in the event pop-up
function renderRealm() {
  const s = state;
  const lands = s.realm.map(t => `<div class="cardx territory ${t.cored ? 'cored' : ''}${t.art ? ` hasart" style="--art:url('${t.art}')` : ''}"><div class="type">Territory${t.cored ? ' · core' : ''}</div><div class="name">${esc(t.name)}</div>
      <div class="text">${esc(t.text)}</div>${t.wonders.length ? `<div class="minis">${t.wonders.map(w => `<div class="minicard${w.art ? ' hasart' : ''}${w.obsolete ? ' obsolete' : ''}"${w.art ? ` style="--art:url('${w.art}')"` : ''}${tipAttr({ type: 'great_wonder', ...w })}><span class="mname">${esc(w.name)}</span><span class="mvp">★ ${w.victoryPoints}</span></div>`).join('')}</div>` : ''}</div>`).join('');
  const settleCard = (me().hand || []).find(c => c.target === 'land');
  const landCard = landCardFn = f => {
    const need = RES.filter(k => f.left[k] > 0);
    const troopsLeft = f.troops - f.troopsPaid, settlersLeft = f.settlers - f.settlersPaid;
    const inputs = `<div class="row small">${need.map(k => `<label class="res r-${k}" style="margin:0">${RES_SHORT[k]} <input type="number" min="0" max="${f.left[k]}" value="0" data-keep="f-${f.id}-${k}" data-fres="${k}"></label>`).join('')}
      ${troopsLeft > 0 ? `<label style="margin:0">Troops <input type="number" min="0" max="${troopsLeft}" value="0" data-keep="f-${f.id}-army" data-farmy></label>` : ''}
      ${settlersLeft > 0 ? `<label style="margin:0" title="Idle people go first, then workers">Settlers <input type="number" min="0" max="${settlersLeft}" value="0" data-keep="f-${f.id}-pop" data-fpop></label>` : ''}</div>
      ${settlersLeft > 0 ? '<div class="small muted">Settlers can be idle people or workers (idle people go first).</div>' : ''}`;
    const canSendNow = f.duringEvent ? s.phase === 'events' && s.pending && !s.pending.ready[s.you] : canAct();
    const button = f.fromEvent
      ? `<button ${canSendNow ? '' : 'disabled'} data-colonize="${f.id}">Send (free)</button>`
      : f.opened
        ? `<button ${myTurn() ? '' : 'disabled'} data-colonize="${f.id}">Send (free)</button>`
        : `<button ${canAct() && settleCard ? '' : 'disabled'} data-settle="${f.id}" title="${settleCard ? '' : 'You need a Settle card'}">Play Settle: make it a colony (1 action)</button>${settleCard ? '' : ' <span class="small muted">needs a Settle card</span>'}`;
    const by = Object.entries(f.bySeat).map(([n, r]) => `<div class="small muted">${esc(n)}: ${resList(r)}</div>`).join('');
    return `<div class="cardx frontier ${f.fromEvent ? 'eventland' : ''}${f.art ? ` hasart" style="--art:url('${f.art}')` : ''}" data-f="${f.id}">
      <div class="type">${f.fromEvent ? 'Found by this event · settle it now or lose it' : f.opened ? `${gloss('Colony')} · being settled` : 'Face-up land'}${f.enemy ? ` · enemy strength ${f.enemy}` : ''}</div>
      <div class="name">${esc(f.name)}</div><div class="text">${esc(f.text)}</div>
      <div class="small">Paid ${resList(f.paid)} of ${resList(f.cost)}${f.troops ? ` · military strength ${f.troopsPaid}/${f.troops}` : ''}${f.settlers ? ` · settlers ${f.settlersPaid}/${f.settlers}` : ''}</div>
      ${by}${inputs}<div class="row">${button}</div></div>`;
  };
  const inPopup = f => f.duringEvent && eventPopupOpen();
  const colonies = s.frontier.filter(f => f.opened && !inPopup(f)).map(landCard).join('');
  const front = s.frontier.filter(f => !f.opened && !inPopup(f)).map(landCard).join('');
  $('realmPanel').innerHTML = `<h2>The realm</h2>
    <p class="muted small">Shared land. Each territory gives every player room for buildings and its bonus. A broken invasion takes a territory (a core territory only loses its core status); with none left, the game is lost.
    World deck: ${s.worldDeck} lands · colonization value ${s.colonizationValue}.</p>
    <div class="cards">${lands}</div>
    ${colonies ? `<h3 style="margin-top:.6rem">${gloss('Colonies')}</h3><p class="muted small">Territories being settled. Anyone can send them resources, troops against their enemy strength (all the troops sent are lost) and settlers, free on their turn, until the whole cost is paid. Then they join the realm.</p><div class="cards">${colonies}</div>` : ''}
    <h3 style="margin-top:.6rem">Unsettled territories</h3><p class="muted small">Play a Settle card on a face-up territory to make it a ${gloss('colony')} (a new one is turned up in its place). A land found by an event must be paid for at once, before the event resolves (anyone, free), or it is lost with everything sent.</p>
    <div class="cards">${front || '<p class="muted">None face up.</p>'}</div>`;
}

$('realmPanel').onclick = $('eventPanel').landClick = e => {
  const b = e.target.closest('[data-colonize],[data-settle]'); if (!b) return;
  const box = b.closest('[data-f]'), resources = {};
  box.querySelectorAll('[data-fres]').forEach(i => { resources[i.dataset.fres] = Math.max(0, +i.value || 0); i.value = 0; });
  const army = box.querySelector('[data-farmy]'), pop = box.querySelector('[data-fpop]');
  const msg = { land: +(b.dataset.colonize || b.dataset.settle), resources, army: army ? +army.value || 0 : 0, population: pop ? +pop.value || 0 : 0 };
  if (army) army.value = 0;
  if (pop) pop.value = 0;
  if (b.dataset.colonize) send({ type: 'colonize', ...msg });
  else send({ type: 'play', card: (me().hand || []).find(c => c.target === 'land').id, ...msg });
};

function renderWonders() {
  const s = state;
  const list = s.greatWonders.filter(w => !w.done).map(w => {
    const total = RES.reduce((a, k) => a + w.cost[k], 0), paid = RES.reduce((a, k) => a + w.paid[k], 0);
    const need = RES.filter(k => w.cost[k] > 0);
    const form = w.done ? '' : `<div class="row small">${need.map(k => `<label class="res r-${k}" style="margin:0">${RES_SHORT[k]} <input type="number" min="0" value="0" data-keep="w-${w.key}-${k}" data-wres="${k}"></label>`).join('')}</div>
      <div class="row small">If this finishes it, place it in <select data-keep="w-${w.key}-where" data-wwhere>${s.realm.map(t => `<option value="${t.id}">${esc(t.name)} · ${t.cored ? 'core' : 'not core'}${t.wonders.length ? ' (' + t.wonders.length + ' wonder' + (t.wonders.length > 1 ? 's' : '') + ')' : ''}</option>`).join('')}</select></div>
      <div class="row">${s.sharedPool ? `<label class="small" style="margin:0"><input type="checkbox" data-keep="w-${w.key}-pool" data-wpool> from shared pool</label>` : ''}
      <button ${myTurn() ? '' : 'disabled'} data-wonder="${w.key}">Contribute (free)</button></div>
      ${room.admin ? `<button class="cheat" title="Admin: finish this wonder now" data-cheat="${w.key}">Complete (admin)</button>` : ''}`;
    const by = Object.entries(w.bySeat).map(([n, r]) => `<div class="small muted">${esc(n)}: ${resList(r)}</div>`).join('');
    return `<div class="cardx wonder ${w.done ? 'done' : ''}${w.art ? ` hasart" style="--art:url('${w.art}')` : ''}" data-w="${w.key}"><div class="type">Great wonder · ${w.victoryPoints} points</div>
      <div class="name">${esc(w.name)}${w.done ? ' ✓' : ''}</div><div class="text">${esc(w.text)}</div>
      <div class="small">Remaining ${resList(Object.fromEntries(RES.map(k => [k, Math.max(0, w.cost[k] - w.paid[k])])))}</div><div class="prog"><div style="width:${total ? 100 * paid / total : 0}%"></div></div>${by}${form}</div>`;
  }).join('');
  const built = s.builtWonders.length ? `<p class="small">Built: ${s.builtWonders.map(w => `<span class="chip"${tipAttr({ type: 'great_wonder', ...w })}>${esc(w.name)} (${w.victoryPoints})${w.obsolete ? ' · obsolete' : ''}</span>`).join('')}</p>` : '';
  $('wonderPanel').innerHTML = `<h2>Great wonders</h2><p class="muted small">Great wonders turn up in the queue; take one to start building it together. Each stands in a territory: lose the territory, lose the wonder. Their points, plus 1 per territory, are your final score. Unfinished wonders are lost when the era ends (half is returned).</p>${built}<div class="cards">${list || '<p class="muted">None under construction.</p>'}</div>`;
}
$('wonderPanel').onclick = e => {
  const c = e.target.closest('[data-cheat]');
  if (c) {
    const where = c.closest('[data-w]').querySelector('[data-wwhere]');
    send({ type: 'cheatWonder', wonder: c.dataset.cheat, territory: where ? +where.value : -1 });
    return;
  }
  const b = e.target.closest('[data-wonder]'); if (!b) return;
  const box = b.closest('[data-w]'), resources = {};
  box.querySelectorAll('[data-wres]').forEach(i => { resources[i.dataset.wres] = Math.max(0, +i.value || 0); });
  const pool = box.querySelector('[data-wpool]');
  const where = box.querySelector('[data-wwhere]');
  send({ type: 'contribute', wonder: b.dataset.wonder, resources, fromPool: !!(pool && pool.checked), territory: where ? +where.value : -1 });
  box.querySelectorAll('[data-wres]').forEach(i => { i.value = 0; });
};

// An event that strikes pops up over the board (with any land it found), so it can't be clicked through unread.
let popupHiddenFor = null, popupLastKey = null;
function pendingKey() { const p = state && state.pending; return p ? (p.id ?? p.name) + '|' + (state.round ?? '') : null; }
function eventPopupOpen() {
  const p = state && state.pending;
  return !!p && !p.ready[state.you] && popupHiddenFor !== pendingKey();
}
// the enemy cards drawn for a raid or an invasion, with your troops on the left and your allies' on the right
function battleHtml(p) {
  if (p.kind !== 'raid' && p.kind !== 'invasion') return '';
  const s = state, you = s.you, mine = s.players[you];
  const cards = (p.enemyCards || []).map(n => `<div class="ecard e${Math.min(n, 4)}" title="An enemy card of strength ${n}"><b>${n}</b><i>strength</i></div>`).join('');
  const fixed = p.enemyFixed ? `<div class="efixed" title="${p.kind === 'invasion' ? 'Players × territories, plus any lasting bonus' : ''}"><b>+${p.enemyFixed}</b><i>${p.kind === 'invasion' ? 'tribes' : 'fixed'}</i></div>` : '';
  const freeOf = o => Math.max(0, o.army - o.committed);
  const sentOf = o => p.troops[o.seat] ?? 0;
  const allies = s.players.filter(o => o.seat !== you);
  const side = (title, free, sent, note) => `<div class="side"><div class="sidehead">${title}</div>
    <div class="troops">⚔ <b>${free}</b> <span class="muted small">troops ready</span></div>
    ${p.kind === 'invasion' ? `<div class="small">Sent to the fight: <b>${sent}</b></div>` : ''}${note ? `<div class="small muted">${note}</div>` : ''}</div>`;
  const defends = p.kind === 'raid' && p.target === you;
  const leftNote = p.kind === 'raid' ? (defends ? 'You defend alone.' : `${esc(s.players[p.target].name)} defends.`) : '';
  return `<div class="battle">
    <div class="enemies"><div class="enemyhead">The enemy comes with <b>${p.strength}</b></div><div class="ecards">${cards}${fixed}</div></div>
    ${side('Your troops', freeOf(mine), sentOf(mine), leftNote)}
    ${side(allies.length ? 'Your allies' : 'No allies', allies.reduce((n, o) => n + freeOf(o), 0), allies.reduce((n, o) => n + sentOf(o), 0), p.kind === 'raid' ? 'A raid is fought alone.' : '')}
  </div>`;
}
function renderEvents() {
  const s = state, p = s.pending;
  if (!p) { popupHiddenFor = null; }
  const popup = eventPopupOpen();
  $('eventPanel').classList.toggle('popup', popup);
  $('eventBackdrop').hidden = !popup;
  let html = popup ? '<h2>An event strikes</h2>' : '<h2>Events</h2>';
  if (p && !popup && !p.ready[s.you]) html += '<button class="primary" data-showpop>Show the event again</button>';
  if (p) {
    const amReady = p.ready[s.you];
    const target = p.target >= 0 ? `<p class="small">Strikes <b>${esc(s.players[p.target].name)}</b>.</p>` : '';
    const matching = (me().hand || []).filter(c => c.type === 'response' && (c.respondsTo.includes('any') || c.respondsTo.includes(p.category) || c.respondsTo.includes(p.key)));
    let controls = '';
    if (!amReady) {
      controls += matching.map(c => `<button data-respond="${c.id}" ${affordable(c.cost) ? '' : 'disabled'}>Play ${esc(c.name)}${c.cost && !RES.every(k => !c.cost[k]) ? ' (' + RES.filter(k => c.cost[k]).map(k => c.cost[k] + ' ' + RES_SHORT[k]).join(', ') + ')' : ''}</button>`).join('');
      if (p.kind === 'invasion') {
        const free = me().army - me().committed;
        controls += `<label class="small" style="margin:0">Send troops <input type="number" min="0" max="${free}" value="${p.troops[s.you] ?? 0}" id="troopIn"> of ${free}</label><button data-troops>Set</button>`;
      }
      if (p.kind === 'opportunity' && p.target === s.you) {
        controls += `<button data-decide="1" class="${p.accept === true ? 'primary' : ''}">Accept</button><button data-decide="0" class="${p.accept === false ? 'primary' : ''}">Decline</button>`;
      }
      if (p.giftOptions) {
        controls += p.giftOptions.length ? `<span class="small">Great Work gives 6 of:</span>` + p.giftOptions.map(r => `<button data-gift="${r}" class="${p.giftChoice === r ? 'primary' : ''}">${r}</button>`).join('') : '<span class="small muted">No great wonder is being built: every player gets +1 production and the card is shuffled back into the event deck.</span>';
      }
      controls += `<button class="primary" data-ready>Done — resolve</button><button data-hidepop title="Look at the board first; it stays pending">Look at the board</button>`;
    } else {
      controls = '<span class="muted small">You are done. Waiting for the others…</span>';
    }
    const waiting = Object.entries(p.ready).filter(([, r]) => !r).map(([seat]) => esc(s.players[seat].name));
    const found = s.frontier.filter(f => f.duringEvent);
    const have = me().resources;
    const wanted = {};                                    // what the event or the responses in hand ask for
    if (p.offerCost) RES.forEach(k => { if (p.offerCost[k]) wanted[k] = Math.max(wanted[k] || 0, p.offerCost[k]); });
    matching.forEach(c => RES.forEach(k => { if (c.cost && c.cost[k]) wanted[k] = Math.max(wanted[k] || 0, c.cost[k]); }));
    const askLine = Object.keys(wanted).length
      ? `<div class="small">${p.offerCost ? `Costs ${resList(p.offerCost)} · ` : ''}You have ${RES.filter(k => wanted[k]).map(k => `<span class="${have[k] >= wanted[k] ? '' : 'bad'}">${have[k]} ${RES_SHORT[k]}</span>`).join(', ')}</div>` : '';
    html += cardHtml(p, `${target}${battleHtml(p)}<div class="preview">${esc(p.preview)}</div>
      ${askLine}<div class="small muted">Your resources: ${resList(have, { all: true })}</div>
      ${found.length ? `<div class="small" style="color:var(--brass)">New land found: ${found.map(f => esc(f.name)).join(', ')}. Settle it before everyone is done, or it is lost.</div>${popup && landCardFn ? '<div class="cards">' + found.map(landCardFn).join('') + '</div>' : ''}` : ''}
      ${p.responses.length ? `<div class="small">Responses: ${p.responses.map(esc).join(', ')}</div>` : ''}
      ${p.kind === 'invasion' ? `<div class="small">Troops sent: ${Object.entries(p.troops).map(([seat, n]) => esc(s.players[seat].name) + ' ' + n).join(', ') || 'none yet'}</div>` : ''}
      <div class="actions">${controls}</div><div class="readylist">${waiting.length ? 'Waiting for: ' + waiting.join(', ') : ''}</div>`, 'pending');
  } else {
    html += `<p class="muted small">After everyone's turn, as many events are drawn from the current event deck as the future deck holds (now <b>${s.futureEvents}</b>). Events that come up go face down into the future deck, which is shuffled into the current deck once those events have resolved.</p>`;
    if (s.threat) html += `<p class="threat-note">⚔ ${s.threat} enemies are massing. When the next invasion comes, ${s.threat} cards are drawn from the enemy deck and added to its strength (players × territories = ${s.players.length * s.realm.length}).</p>`;
  }
  if (s.crises.length) {
    html += '<h3>Crises in effect</h3><div class="cards">' + s.crises.map(c => cardHtml(c, `<div class="small" style="color:var(--err)">Round ${c.round} of ${c.rounds}</div>`)).join('') + '</div>';
  }
  if (s.persistentEvents.length) {
    html += '<h3>Lasting events</h3><div class="cards">' + s.persistentEvents.map(c => cardHtml(c,
      `<div class="actions"><button ${canAct() && affordable(c.cleanse) ? '' : 'disabled'} data-cleanse="${c.id}">Lift for ${resList(c.cleanse)} (1 action)</button></div>`)).join('') + '</div>';
  }
  $('eventPanel').innerHTML = html;
  $('eventPanel').classList.toggle('pending', !!p);
}
$('eventPanel').onclick = e => {
  if (e.target.closest('[data-colonize],[data-settle]')) return $('eventPanel').landClick(e);
  const t = e.target.closest('button'); if (!t) return;
  if ('hidepop' in t.dataset) { popupHiddenFor = pendingKey(); renderEvents(); renderRealm(); }
  else if ('showpop' in t.dataset) { popupHiddenFor = null; renderEvents(); renderRealm(); }
  else if (t.dataset.respond) send({ type: 'respond', card: +t.dataset.respond });
  else if ('troops' in t.dataset) send({ type: 'troops', troops: +$('troopIn').value || 0 });
  else if (t.dataset.gift) send({ type: 'decide', resource: t.dataset.gift });
  else if (t.dataset.decide) send({ type: 'decide', accept: t.dataset.decide === '1' });
  else if ('ready' in t.dataset) {
    const tin = $('troopIn');
    if (tin && (+tin.value || 0) !== (state.pending.troops[state.you] ?? 0)) send({ type: 'troops', troops: +tin.value || 0 });
    send({ type: 'ready' });
  } else if (t.dataset.cleanse) send({ type: 'cleanse', event: +t.dataset.cleanse });
};

// A card as a small card (art, name): in the tech list, and in a building's upgrade slot.
function miniCard(c, extra = '', cls = '') {
  return `<div class="minicard tall${c.art ? ' hasart' : ''} ${cls}" data-key="${c.key}"${c.art ? ` style="--art:url('${c.art}')"` : ''}${tipAttr(c)}>${c.slottable ? '<span class="slottag">Bonus slot</span>' : ''}<span class="mname">${esc(c.name)}</span>${extra}</div>`;
}
// The technologies researched so far (global: they help every player), with what each does.
function renderTechs() {
  const s = state, list = s.players.flatMap(o => o.techs.map(t => ({ t, by: o.name })));
  const mine = me(), loose = new Set((mine?.slotCards || []).map(c => c.key));
  const inSlot = new Set([...(mine?.buildings || []).flatMap(b => (b.upgrades || []).map(u => u.key)), ...Object.values(mine?.units || {}).flatMap(u => (u.upgrades || []).map(x => x.key))]);
  $('techPanel').innerHTML = `<h2>Technologies <span class="muted small">(${list.length})</span></h2>` + (list.length
    ? `<p class="muted small" style="margin:.1rem 0 .3rem">Drag a card with a bonus into an upgrade slot of one of your buildings (or click it, then the slot).</p><div class="minis">${list.map(({ t, by }) => {
      const can = loose.has(t.key), used = inSlot.has(t.key);
      return miniCard(t, `<span class="mby">${esc(by)}</span>${used ? '<span class="mtag">in a slot</span>' : can ? '<span class="mtag go">needs a slot</span>' : ''}`, `${can ? 'draggable' : ''} ${used ? 'used' : ''} ${pickedCard === t.key ? 'picked' : ''}`).replace('<div class="minicard', can ? '<div draggable="true" class="minicard' : '<div class="minicard');
    }).join('')}</div>`
    : '<p class="muted small">None yet. Technologies help every player once anyone has researched them.</p>');
  // the lasting bonuses that aren't technologies: minor wonders such as Roman Roads
  const bonus = s.players.flatMap(o => o.minorWonders.map(t => ({ t, by: o.name, mine: o.seat === s.you })));
  $('bonusPanel').innerHTML = `<h2>Bonuses <span class="muted small">(${bonus.length})</span></h2>` + (bonus.length
    ? `<div class="minis">${bonus.map(({ t, by, mine }) => {
      const can = mine && loose.has(t.key), used = mine && inSlot.has(t.key);
      const card = miniCard(t, `<span class="mby">${esc(by)}</span>${used ? '<span class="mtag">in a slot</span>' : can ? '<span class="mtag go">needs a slot</span>' : ''}`, `${can ? 'draggable' : ''} ${used ? 'used' : ''} ${pickedCard === t.key ? 'picked' : ''}`).replace('<div class="minicard', can ? '<div draggable="true" class="minicard' : '<div class="minicard');
      return `<div class="minibox">${card}${mine ? `<button class="secondary tiny" data-removebonus="${t.key}" data-bname="${esc(t.name)}">Remove</button>` : ''}</div>`;
    }).join('')}</div>`
    : '<p class="muted small">None yet. Minor wonders (like Roman Roads) and other lasting bonuses show here.</p>');
}
$('bonusPanel').onclick = e => {
  const b = e.target.closest('[data-removebonus]'); if (!b) return;
  if (!confirm(`Are you sure you want to remove ${b.dataset.bname}? The bonus and its card are gone for good.`)) return;
  send({ type: 'removeBonus', card: b.dataset.removebonus });
};
let growCb = null;
// What one more worker in a building makes each round (technologies and wonders included), e.g. "+2 food +1 production".
function eachText(b) {
  const parts = Object.entries(b.each || {}).filter(([, n]) => n).map(([r, n]) => `${n > 0 ? '+' : ''}${n} ${r}`);
  return `<span class="small al-num">${parts.length ? parts.join(' ') : 'makes nothing'} per worker</span>`;
}

function openGrowChoice(free, cb) {
  growCb = cb || (id => send({ type: 'grow', building: id }));
  const box = $('growBox');
  box.innerHTML = `<h2>Where does the new person work?</h2><div class="column">${free.map(b =>
    `<button data-gb="${b.id}">${esc(b.name)} <span class="muted small">(${b.workers}/${b.slots} workers)</span> ${eachText(b)}</button>`).join('')}</div>
    <div class="row"><button data-gcancel>Cancel</button></div>`;
  $('growModal').hidden = false;
}
$('growModal').onclick = e => {
  const t = e.target.closest('button');
  if (t && t.dataset.gb && growCb) growCb(+t.dataset.gb);
  if (t || e.target === $('growModal')) $('growModal').hidden = true;
};

function renderCiv() {
  const s = state, p = me(), act = canAct();
  const capOf = id => (s.buildable || []).find(x => x.id === id)?.capacity;
  // every building, plus land-bound types the land has room for but that aren't built (all grey)
  const rows = [...p.buildings];
  for (const b of s.buildable || []) {
    if (b.capacity && !p.buildings.some(x => x.type === b.id)) rows.push({ id: null, type: b.id, name: b.name, workers: 0, slots: 0, level: 0, each: b.each, unbuilt: true });
  }
  const blds = rows.map(b => {
    const cap = capOf(b.type);
    const room = cap != null ? Math.max(0, cap - b.slots) : 0;
    const dots = Array.from({ length: b.slots }, (_, i) => `<span class="slot ${i < b.workers ? 'full' : ''}" title="${i < b.workers ? 'worker' : 'empty slot'}"></span>`).join('')
      + Array.from({ length: b.inactive || 0 }, (_, i) => `<span class="slot off ${b.slots + i < b.workers ? 'full' : ''}" title="inactive: above what your land allows"></span>`).join('')
      + Array.from({ length: room }, () => '<span class="slot room" title="room on your land: build to use it"></span>').join('');
    const controls = b.id == null ? '<span class="small muted">no slots yet: build it to put workers here</span>' : `
      <button class="tiny" ${act && p.idle > 0 && b.workers < b.slots ? '' : 'disabled'} data-move-in="${b.id}" title="Move an idle worker here (1 action)">+ worker</button>
      <button class="tiny" ${act && b.workers > 0 ? '' : 'disabled'} data-move-out="${b.id}" title="Make a worker idle (1 action)">− worker</button>`;
    // Expand sits beside every building you own. When it can't be used it stays, greyed out, and says why right beside it.
    const ex = b.id != null ? b.expand : null;
    const expand = ex ? (() => {
      const short = RES.filter(k => (me().resources[k] || 0) < (ex.cost[k] || 0)).map(k => `${(ex.cost[k] || 0) - (me().resources[k] || 0)} more ${RES_SHORT[k]}`);
      const why = ex.why ? ex.why
        : s.phase !== 'turns' ? 'You can only expand during the turns.'
        : me().done ? 'You are done for the round.'
        : s.actionsLeft <= 0 ? 'You have no actions left this turn.'
        : short.length ? 'You need ' + short.join(' and ') + '.' : '';
      const label = why ? 'Expand' : `Expand (+${ex.add}) — ${resList(ex.cost)}`;
      return `<button class="tiny" ${why ? 'disabled' : ''} data-build="${b.type}" title="${esc(why || 'Add worker slots (+' + ex.add + '); each level costs 1 more production')}">${label}</button>${why ? `<span class="small muted whynot">${esc(why)}</span>` : ''}`;
    })() : '';
    return `<div class="bld"><span class="bname">${esc(b.name)}${b.level > 1 ? ` <span class="chip">level ${b.level}</span>` : ''}</span>${expand}
      <span class="slots">${dots}</span>${controls}
      ${b.unbuilt ? `<span class="makes muted" title="What each worker here would make every round, once you build it">${eachText(b)}</span>` : ''}
      ${b.id != null ? `<span class="makes" title="${esc(Object.entries(b.each || {}).map(([r, n]) => `${n} ${r} per worker`).join(', ') || 'makes nothing')} (technologies included)">${Object.keys(b.makes || {}).length ? resList(b.makes, { signed: true }) : '<span class="muted">—</span>'}</span>` : ''}
      ${cap != null ? `<span class="small muted">${b.slots}/${cap} slots built</span>` : ''}${b.inactive ? `<span class="small bad">${b.inactive} inactive (over the land limit)</span>` : ''}
      ${b.id != null ? `<div class="upgrades">${(b.upgrades || []).map(u => `<div class="uslot full" data-taken-btype="${b.type}">${miniCard(u, `<button class="tiny uout" ${act ? '' : 'disabled'} data-unslot="${u.key}" title="Take it out (1 action)">×</button>`)}</div>`).join('')}${Array.from({ length: Math.max(0, (b.upgradeSlots || 0) - (b.upgrades || []).length) }, () => `<div class="uslot" data-slot-into="${b.id}" data-btype="${b.type}" title="Upgrade slot: drop a technology or minor wonder here (free). Taking it out later costs 1 action."><span>＋<br>upgrade slot</span></div>`).join('')}</div>` : ''}</div>`;
  }).join('');
  const unitSlot = (key, u) => `${(u.upgrades || []).map(x => `<div class="uslot full" data-taken-unit="${key}">${miniCard(x, `<button class="tiny uout" ${act ? '' : 'disabled'} data-unslot="${x.key}" title="Take it out (1 action)">×</button>`)}</div>`).join('')}${Array.from({ length: Math.max(0, (u.slots || 0) - (u.upgrades || []).length) }, () => `<div class="uslot" data-slot-into="${key}" title="Bonus slot: drop a card here (free). Taking it out later costs 1 action."><span>＋<br>bonus slot</span></div>`).join('')}`;
  const units = p.units || {};
  const peopleRows = `<div class="bld"><span class="bname">Idle population</span><span class="small muted">${p.idle} idle</span>
      ${(units.population?.slots || 0) ? `<div class="upgrades">${unitSlot('population', units.population)}</div>` : '<span class="small muted">no bonus slot</span>'}</div>
    <div class="bld"><span class="bname">Warriors</span><span class="small muted">${p.army} troops${p.strength !== p.army ? ` (strength ${p.strength})` : ''}</span><span class="small" title="Food the troops cost every round">upkeep ${p.troopUpkeep ? '−' + p.troopUpkeep + ' food' : 'none'}</span>
      ${(units.warriors?.slots || 0) ? `<div class="upgrades">${unitSlot('warriors', units.warriors)}</div>` : '<span class="small muted">no bonus slot</span>'}</div>`;
  const moveOpts = [['idle', `Idle (${p.idle})`], ...p.buildings.map(b => [b.id, `${b.name} #${b.id} (${b.workers}/${b.slots})${Object.entries(b.each || {}).filter(([, n]) => n).length ? ' · ' + Object.entries(b.each).filter(([, n]) => n).map(([r, n]) => `${n > 0 ? '+' : ''}${n} ${r}`).join(' ') + ' each' : ''}`])]
    .map(([v, t]) => `<option value="${v}">${esc(t)}</option>`).join('');
  const build = (s.buildable || []).filter(b => !b.owned).map(b => {
    const full = b.capacity != null && b.slots >= b.capacity;
    const add = b.capacity != null ? Math.min(b.slotsAdded, b.capacity - b.slots) : b.slotsAdded;
    return `<button ${act && !full && affordable(b.cost) ? '' : 'disabled'} data-build="${b.id}" title="${esc(b.text)}">${full ? `${esc(b.name)}: no room — settle more land`
      : b.owned ? `Expand ${esc(b.name)} (+${add} slot${add > 1 ? 's' : ''})` : `Build ${esc(b.name)}`}${full ? '' : ' — ' + resList(b.cost)}</button>`;
  }).join('');
  $('civPanel').className = 'panel mine';
  $('civPanel').innerHTML = `<h2>Your people — ${esc(p.name)}</h2>
    <div class="row">${resList(p.resources, { all: true })}</div>
    <div class="row small muted">Per round: ${resList(p.income, { signed: true, src: true })} (food after feeding your people)</div>
    <div class="row small">Net per round, after upkeep: ${resList(p.net, { signed: true, src: true })}</div>
    <div class="row small">Population <b>${p.population}</b> · idle ${p.idle} · Army <b>${p.army}</b>${p.strength !== p.army ? ` (strength ${p.strength})` : ''}${p.committed ? ` (${p.committed} away at war)` : ''} · raid defense +${p.raidDefense} · hand ${p.handSize}/${p.handLimit}</div>
    ${(() => { const techs = s.players.flatMap(o => o.techs); return techs.length ? `<div class="small">Technologies (they help everyone): ${techs.map(t => `<span class="chip"${tipAttr(t)}>${esc(t.name)}</span>`).join('')}</div>` : ''; })()}
    ${p.wonderUpkeep ? `<div class="small">Upkeep for great wonders of earlier eras: <b>${p.wonderUpkeep} production</b> every round.</div>` : ''}
    ${p.minorWonders.length ? `<div class="small">${p.minorWonders.map(t => `<span class="chip"${tipAttr(t)}>★ ${esc(t.name)}</span>`).join('')}</div>` : ''}
    ${s.strengthPerTwoTroops || s.freeSettlers ? `<div class="small muted">${s.strengthPerTwoTroops ? `Military strength +${s.strengthPerTwoTroops} per 2 troops. ` : ''}${s.freeSettlers ? `Settling takes ${s.freeSettlers} settler${s.freeSettlers > 1 ? 's' : ''} less.` : ''}</div>` : ''}
    <h3 style="margin-top:.5rem">Buildings</h3><p class="small muted" style="margin:0">● worker · ○ empty slot · <span style="opacity:.5">●</span> room on your land, not built yet</p>${blds}
    <h3 style="margin-top:.5rem">Population</h3>${peopleRows}
    <div class="row small">Move a worker <select id="mvFrom" data-keep="mvFrom">${moveOpts}</select> → <select id="mvTo" data-keep="mvTo">${moveOpts}</select><button ${act ? '' : 'disabled'} data-move>Move (1 action)</button></div>
    <h3>Actions</h3><p class="small muted" style="margin:0">Building something you already have adds worker slots to it; each level costs 1 more production. Gatherers, hunters, farms and mines need land.</p>
    <div class="row">${build}</div>
    <div class="row">
      <button ${act && affordable(s.rules.growthCost) ? '' : 'disabled'} data-grow>Grow +1 Population — ${resList(s.rules.growthCost)}</button>
      <button ${(act || (p.freeRecruit && myTurn())) && affordable(s.rules.recruitCost) ? '' : 'disabled'} data-recruit title="${(p.freeRecruit ? 'Your leader trains the first troop each round without an action; it is used first. ' : '') + 'One more troop adds ' + (p.troopGain ?? 1) + ' military strength (now ' + p.strength + ' → ' + (p.strength + (p.troopGain ?? 1)) + '). Upkeep ' + (p.troopUpkeepGain ? '+' + p.troopUpkeepGain + ' food each round (now ' + p.troopUpkeep + ' → ' + (p.troopUpkeep + p.troopUpkeepGain) + ')' : 'does not rise (troops cost no upkeep, or this one is free)')}">Train 1 troop${p.freeRecruit ? ' (free: no action)' : ''} — ${resList(s.rules.recruitCost)}</button>
      ${state.phase === 'turns' && me().done
        ? '<button class="primary" data-resume title="You can keep playing your turn until the next round begins (until everyone is done)">Stop being done — keep playing</button>'
        : `<button class="primary" ${myTurn() ? '' : 'disabled'} data-end>Done for the round</button>`}
    </div>
    ${s.sharedPool ? `<h3>Shared pool</h3><div class="row">${resList(s.sharedPool, { all: true })}</div>
      <div class="row small">${RES.map(k => `<label class="res r-${k}" style="margin:0">${RES_SHORT[k]} <input type="number" min="0" value="0" data-keep="pool-${k}" data-pres="${k}"></label>`).join('')}</div>
      <div class="row"><button data-deposit>Put in</button><button data-withdraw>Take out</button></div>` : ''}`;
}
// Hover a card that can go into a bonus slot: a gold arrow points from it to every slot it fits.
function clearSlotArrows() { const o = document.getElementById('slotArrows'); if (o) o.remove(); }
function drawSlotArrows(cardEl) {
  clearSlotArrows();
  const key = cardEl.dataset.key, targets = [...document.querySelectorAll('.uslot[data-slot-into]')].filter(el => slotFits(key, el));
  // slots that are already taken by another card but are of a kind the card fits: a red arrow (it can't go in until that card is taken out)
  const taken = [...document.querySelectorAll('.uslot.full[data-taken-btype], .uslot.full[data-taken-unit]')].filter(el => takenFits(key, el));
  if (!targets.length && !taken.length) return;
  const NS = 'http://www.w3.org/2000/svg', svg = document.createElementNS(NS, 'svg');
  svg.id = 'slotArrows';
  svg.setAttribute('style', 'position:fixed;inset:0;width:100vw;height:100vh;pointer-events:none;z-index:60;overflow:visible');
  svg.innerHTML = '<defs><marker id="slotArrowHead" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0,0 L10,5 L0,10 z" fill="#ffd866"/></marker><marker id="slotArrowHeadRed" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0,0 L10,5 L0,10 z" fill="#ff5a4a"/></marker></defs>';
  const a = cardEl.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
  for (const [el, red] of [...targets.map(x => [x, false]), ...taken.map(x => [x, true])]) {
    const b = el.getBoundingClientRect(), bx = b.left + b.width / 2, by = b.top + b.height / 2;
    // stop short of the slot's edge so the head is visible, and bend the line a little
    const dx = bx - ax, dy = by - ay, len = Math.hypot(dx, dy) || 1, off = Math.min(b.width, b.height) / 2 + 6;
    const ex = bx - dx / len * off, ey = by - dy / len * off, cx = (ax + ex) / 2 - dy * 0.12, cy = (ay + ey) / 2 + dx * 0.12;
    const path = document.createElementNS(NS, 'path');
    path.setAttribute('d', `M${ax},${ay} Q${cx},${cy} ${ex},${ey}`);
    path.setAttribute('fill', 'none'); path.setAttribute('stroke', red ? '#ff5a4a' : '#ffd866'); path.setAttribute('stroke-width', '3');
    path.setAttribute('stroke-dasharray', '7 5'); path.setAttribute('marker-end', red ? 'url(#slotArrowHeadRed)' : 'url(#slotArrowHead)');
    path.setAttribute('style', red ? 'filter:drop-shadow(0 0 4px rgba(255,90,74,.9))' : 'filter:drop-shadow(0 0 4px rgba(240,200,80,.9))');
    svg.appendChild(path);
    el.classList.add(red ? 'pointed-red' : 'pointed');
  }
  document.body.appendChild(svg);
}
document.addEventListener('mouseover', e => { const c = e.target.closest && e.target.closest('.minicard.draggable[data-key]'); if (c) drawSlotArrows(c); });
document.addEventListener('mouseout', e => { const c = e.target.closest && e.target.closest('.minicard.draggable[data-key]'); if (c && !c.contains(e.relatedTarget)) { clearSlotArrows(); document.querySelectorAll('.uslot.pointed, .uslot.pointed-red').forEach(x => x.classList.remove('pointed', 'pointed-red')); } });
// Everything the hover help draws (arrows, glowing targets, the slot popup) is dropped whenever the pointer leaves the card, a card
// is picked up or clicked, the page redraws or scrolls, or the window loses focus: a missed mouseout must never leave it stuck.
// A word with a hover explanation (a floating note, so cards that clip their contents don't cut it off).
const GLOSS = {
  colony: 'A territory that is being settled. Anyone can send it resources, troops against its enemy strength (all the troops sent are lost) and settlers, free on their turn, until its whole cost is paid. Then it joins the realm.',
};
function gloss(html) { return String(html).replace(/\b(colony|colonies)\b/gi, m => `<span class="gloss" data-gloss="colony">${m}</span>`); }
document.addEventListener('mouseover', e => {
  const g = e.target.closest && e.target.closest('[data-gloss]');
  let tip = document.getElementById('glossTip');
  if (!g) { if (tip) tip.hidden = true; return; }
  if (!tip) { tip = document.createElement('div'); tip.id = 'glossTip'; document.body.appendChild(tip); }
  tip.textContent = GLOSS[g.dataset.gloss] || '';
  tip.hidden = false;
  const r = g.getBoundingClientRect();
  tip.style.left = Math.max(8, Math.min(window.innerWidth - tip.offsetWidth - 8, r.left)) + 'px';
  tip.style.top = (r.bottom + tip.offsetHeight + 12 > window.innerHeight ? r.top - tip.offsetHeight - 6 : r.bottom + 6) + 'px';
});
function clearHoverHelp() {
  const t = document.getElementById('glossTip'); if (t) t.hidden = true;
  clearSlotArrows();
  hideSlotTip();
  hideDeckTip();
  document.querySelectorAll('.uslot.pointed, .uslot.pointed-red').forEach(x => x.classList.remove('pointed', 'pointed-red'));
}
document.addEventListener('mouseover', e => {
  if (document.getElementById('slotArrows') && !(e.target.closest && e.target.closest('.minicard.draggable[data-key]'))) clearHoverHelp();
});
document.addEventListener('dragstart', clearHoverHelp);
document.addEventListener('mousedown', clearHoverHelp, true);
document.addEventListener('scroll', clearHoverHelp, true);
window.addEventListener('blur', clearHoverHelp);
document.addEventListener('mouseleave', clearHoverHelp);
// Hover the event deck: a popup lists every event in it (a count for those that are in it more than once).
function hideDeckTip() { const o = document.getElementById('deckTip'); if (o) o.remove(); }
document.addEventListener('mouseover', e => {
  const pile = e.target.closest && e.target.closest('#eventDeckPile');
  if (!pile || pile.contains(e.relatedTarget)) return;
  hideDeckTip();
  const s = state, entries = Object.entries(s.eventDeckContents || {}).sort((a, b) => a[0].localeCompare(b[0]));
  const tip = document.createElement('div');
  tip.id = 'deckTip';
  tip.innerHTML = `<b>Current event deck: ${s.eventDeck} cards</b><div class="small muted">${s.futureEvents} will be drawn when the round's events begin. Events you draw or take on go face down into the future deck. The order is hidden: which one comes next is not shown.</div>`
    + (entries.length ? `<ul>${entries.map(([n, c]) => `<li>${esc(n)}${c > 1 ? ` <b>×${c}</b>` : ''}</li>`).join('')}</ul>` : '<div class="small muted">The deck is empty.</div>');
  document.body.appendChild(tip);
  const r = pile.getBoundingClientRect(), w = tip.offsetWidth, h = tip.offsetHeight;
  tip.style.left = Math.max(4, Math.min(innerWidth - w - 4, r.left - w - 8)) + 'px';
  tip.style.top = Math.max(4, Math.min(innerHeight - h - 4, r.top + r.height / 2 - h / 2)) + 'px';
});
document.addEventListener('mouseout', e => { const pile = e.target.closest && e.target.closest('#eventDeckPile'); if (pile && !pile.contains(e.relatedTarget)) hideDeckTip(); });
// Hover an empty bonus slot: a popup lists the cards you hold that fit it (click one, then the slot, or drag it in).
function hideSlotTip() { const o = document.getElementById('slotTip'); if (o) o.remove(); }
document.addEventListener('mouseover', e => {
  const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]:not(.full)');
  if (!sl || sl.contains(e.relatedTarget)) return;
  hideSlotTip();
  const fits = ((me() || {}).slotCards || []).filter(c => slotFits(c.key, sl));
  const tip = document.createElement('div');
  tip.id = 'slotTip';
  tip.innerHTML = fits.length
    ? `<b>Cards you can put here</b><div class="stip-cards">${fits.map(c => cardHtml(c)).join('')}</div>`
    : '<b>Nothing fits here yet</b><div class="small muted">You hold no technology or bonus that fits this slot.</div>';
  document.body.appendChild(tip);
  const r = sl.getBoundingClientRect(), w = tip.offsetWidth, h = tip.offsetHeight;
  tip.style.left = Math.max(4, Math.min(window.innerWidth - w - 4, r.left + r.width / 2 - w / 2)) + 'px';
  tip.style.top = (r.top - h - 8 > 4 ? r.top - h - 8 : r.bottom + 8) + 'px';
});
document.addEventListener('mouseout', e => { const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]'); if (sl && !sl.contains(e.relatedTarget)) hideSlotTip(); });
// An empty slot glows gold (pulsing) while you hold a bonus card that fits it.
function markFreeSlots() {
  const cards = (me() || {}).slotCards || [];
  document.querySelectorAll('.uslot[data-slot-into]').forEach(el => el.classList.toggle('avail', cards.some(c => slotFits(c.key, el))));
}
// Putting a card in an upgrade slot: drag it there, or click the card and then the slot.
let pickedCard = null, dragCard = null;
// Some cards fit only certain buildings (Fire: hunters or gatherers): the card def says which.
function slotFits(key, slotEl) {
  const def = ((me() || {}).slotCards || []).find(c => c.key === key);
  const unit = slotEl.dataset.slotInto === 'warriors' || slotEl.dataset.slotInto === 'population';
  if (def && def.slotsInto === 'warriors') return slotEl.dataset.slotInto === 'warriors';      // Spearmen go only into the warriors
  if (unit) return false;                                                                       // building bonuses never go into the units
  return !def || !def.slotIn || !slotEl.dataset.btype || def.slotIn.includes(slotEl.dataset.btype);
}
// A slot already holding a card, of a kind the card fits (by the building it is in, or the warriors).
function takenFits(key, slotEl) {
  const def = ((me() || {}).slotCards || []).find(c => c.key === key);
  if (!def) return false;
  if (slotEl.dataset.takenUnit) return def.slotsInto === 'warriors' && slotEl.dataset.takenUnit === 'warriors';
  if (def.slotsInto === 'warriors') return false;
  return !def.slotIn || def.slotIn.includes(slotEl.dataset.takenBtype);
}
function putInSlot(key, building) {
  const el = document.querySelector(`#techPanel .minicard[data-key="${key}"], #bonusPanel .minicard[data-key="${key}"]`);
  if (el) techRects[key] = el.getBoundingClientRect();
  slotWatch.add(key);
  pickedCard = null;
  send({ type: 'slot', card: key, building: /^\d+$/.test(building) ? +building : building });
}
document.addEventListener('dragstart', e => {
  const c = e.target.closest && e.target.closest('[draggable="true"][data-key]'); if (!c) return;
  dragCard = c.dataset.key;
  e.dataTransfer.setData('text/plain', dragCard);
  e.dataTransfer.effectAllowed = 'move';
  document.querySelectorAll('.uslot[data-slot-into]').forEach(x => { if (slotFits(dragCard, x)) x.classList.add('ready'); });
});
document.addEventListener('dragend', () => { dragCard = null; document.querySelectorAll('.uslot.ready, .uslot.over').forEach(x => x.classList.remove('ready', 'over')); });
document.addEventListener('dragover', e => { const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]'); if (sl && dragCard && slotFits(dragCard, sl)) { e.preventDefault(); sl.classList.add('over'); } });
document.addEventListener('dragleave', e => { const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]'); if (sl) sl.classList.remove('over'); });
document.addEventListener('drop', e => {
  const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]'); if (!sl || !dragCard || !slotFits(dragCard, sl)) return;
  e.preventDefault();
  putInSlot(dragCard, sl.dataset.slotInto);
});
document.addEventListener('click', e => {
  const sl = e.target.closest && e.target.closest('.uslot[data-slot-into]');
  if (sl && pickedCard) return slotFits(pickedCard, sl) ? putInSlot(pickedCard, sl.dataset.slotInto) : undefined;
  const c = e.target.closest && e.target.closest('#techPanel .minicard.draggable, #bonusPanel .minicard.draggable');
  if (c) { pickedCard = pickedCard === c.dataset.key ? null : c.dataset.key; document.querySelectorAll('.picked').forEach(x => x.classList.remove('picked')); if (pickedCard) c.classList.add('picked'); }
});
$('civPanel').onclick = e => {
  const t = e.target.closest('button'); if (!t) return;
  const d = t.dataset;
  if (d.unslot) send({ type: 'unslot', card: d.unslot });
  else if (d.moveIn) send({ type: 'move', from: 'idle', to: +d.moveIn });
  else if (d.moveOut) send({ type: 'move', from: +d.moveOut, to: 'idle' });
  else if ('move' in d) {
    const f = $('mvFrom').value, to = $('mvTo').value;
    send({ type: 'move', from: f === 'idle' ? 'idle' : +f, to: to === 'idle' ? 'idle' : +to });
  } else if (d.build) send({ type: 'build', building: d.build });
  else if ('grow' in d) {
    // more than one building with a free slot: choose where the new person works
    const free = (me().buildings || []).filter(b => b.workers < b.slots);
    if (free.length > 1) openGrowChoice(free); else send({ type: 'grow' });
  }
  else if ('recruit' in d) send({ type: 'recruit' });
  else if ('end' in d) send({ type: 'endTurn' });
  else if ('resume' in d) send({ type: 'resumeTurn' });
  else if ('deposit' in d || 'withdraw' in d) {
    const resources = {};
    document.querySelectorAll('[data-pres]').forEach(i => { resources[i.dataset.pres] = Math.max(0, +i.value || 0); i.value = 0; });
    send({ type: 'deposit' in d ? 'deposit' : 'withdraw', resources });
  }
};

// Why a card in your hand can't be played right now ('' if it can): shown on the card when you hover it.
function whyNot(c, faceUp, opts) {
  const s = state, p = me();
  if (c.type === 'response') return '';
  if (c.blocked) return c.blocked;
  if (s.result) return 'The game is over.';
  if (s.phase !== 'turns') return 'Cards are played in the turns phase.';
  if (p.done) return 'You are done for the round.';
  if (s.actionsLeft <= 0) return 'You have no actions left this round.';
  const short = cost => RES.filter(k => (p.resources[k] || 0) < (cost?.[k] || 0)).map(k => `${cost[k]} ${k} (you have ${p.resources[k] || 0})`);
  if (c.type === 'leader') {
    const have = RES.reduce((n, k) => n + (p.resources[k] || 0), 0);
    return have >= s.leaderCost ? '' : `You need ${s.leaderCost} resources of any kind (you have ${have}).`;
  }
  const lack = short(c.cost);
  if (lack.length && !(c.type === 'tech' && p.freeTech)) return 'You need ' + lack.join(' and ') + '.';
  if (c.target === 'land' && !faceUp.length) return 'There is no unsettled territory to turn into a colony.';
  if (opts && !opts.length) return c.target === 'territory' ? 'You have no territory it can be used on.' : 'There is no player to put it on.';
  if (c.target === 'troops' && p.army - p.committed < 1) return 'You have no free troops to send.';
  return '';
}
function renderHand() {
  const s = state, p = me(), act = canAct();
  const others = s.players.filter(o => o.seat !== s.you);
  const over = p.hand.length > p.handLimit;
  const faceUpLands = s.frontier.filter(f => !f.fromEvent && !f.opened);
  const optsFor = c => c.target === 'territory' ? s.realm.filter(t => !t.cored)
    : c.target === 'player' ? others
    : c.target === 'host' ? s.players.filter(o => !c.otherOnly || o.seat !== s.you) : null;
  const cards = p.hand.map(c => {
    const html = renderHandCard(c);
    const why = whyNot(c, faceUpLands, optsFor(c));
    return why ? html.replace('<div class="cardx ', `<div data-why="${esc(why)}" class="cardx blocked `) : html;
  }).join('');
  function renderHandCard(c) {
    const playable = c.type !== 'response';
    const give = others.length && p.giveCards ? `<label class="small" style="margin:0"><input type="checkbox" data-pickgive="${c.id}" data-keep="pg-${c.id}"> give</label>` : '';
    if (c.target === 'land') {
      const faceUp = s.frontier.filter(f => !f.fromEvent && !f.opened);
      const pick = faceUp.length ? `<select id="land-${c.id}" data-keep="land-${c.id}">${faceUp.map(f => `<option value="${f.id}">${esc(f.name)}</option>`).join('')}</select>` : '';
      return cardHtml(c, `<div class="actions">${pick}<button ${act && faceUp.length && affordable(c.cost) ? '' : 'disabled'} data-playland="${c.id}">Play: make it a colony</button>
        <button class="tiny" data-discard="${c.id}">Discard</button>${give}</div><div class="small muted">Or use it on a land in the realm panel.</div>`);
    }
    if (c.type === 'leader') {
      const have = RES.reduce((n, k) => n + (p.resources[k] || 0), 0);
      const inputs = RES.map(k => `<label class="small" style="margin:0 .4rem 0 0">${RES_SHORT[k]} <input type="number" min="0" value="0" style="width:3.2rem" data-lres="${c.id}:${k}" data-keep="lres-${c.id}-${k}"></label>`).join('');
      return cardHtml(c, `<div class="small">Cost: ${s.leaderCost} of any resources (4 per era) — leave blank to pay with what you have most of. It replaces ${p.leader ? esc(p.leader.name) : 'nobody'}.</div>
        <div class="row">${inputs}</div><div class="actions"><button ${act && have >= s.leaderCost ? '' : 'disabled'} data-playleader="${c.id}">Play (1 action)</button><button class="tiny" data-discard="${c.id}">Discard</button>${give}</div>`);
    }
    const opts = c.target === 'territory' ? s.realm.filter(t => !t.cored).map(t => [t.id, t.name])
      : c.target === 'player' ? others.map(o => [o.seat, o.name])
      : c.target === 'host' ? [...s.players.filter(o => !c.otherOnly || o.seat !== s.you).map(o => [o.seat, o.seat === s.you ? `${o.name} (you)` : o.name]), [-1, 'Keep it unused']] : null;
    const tradeText = o => `every round pay ${resList(o.give)} → your teammate gets ${resList(o.get)} every round`;
    const rl = m => RES.filter(r => m[r]).map(r => m[r] + ' ' + r).join(', ');
    const tradeInputs = c.trade ? `<div class="row small">Every round you pay, and the player whose slot it sits in gets:<select id="opt-${c.id}" data-keep="opt-${c.id}">${c.trade.map((o, k) => `<option value="${k}">pay ${rl(o.give)} → they get +${rl(o.get)}</option>`).join('')}</select></div>`
      : c.steal ? `<div class="row small">Every round:<select id="opt-${c.id}" data-keep="opt-${c.id}">${c.steal.map((o, k) => `<option value="${k}">you get +${rl(o.get)}, they lose ${rl(o.lose)}</option>`).join('')}</select></div>`
      : c.choose ? `<div class="row small">Take:<select id="ch-${c.id}" data-keep="ch-${c.id}">${c.choose.map(r => `<option value="${r}">${cap(r)}</option>`).join('')}</select></div>` : '';
    const strikeInput = c.target === 'troops' ? `<label class="small">Troops to send <input type="number" id="trp-${c.id}" data-keep="trp-${c.id}" min="1" max="${Math.max(1, Math.min(p.army - p.committed, Math.ceil(s.threat / c.killsPerTroop) || 1))}" value="1" style="width:4rem"></label> <span class="small muted">(${s.threat} massing; each troop kills ${c.killsPerTroop})</span>` : '';
    const pickTarget = strikeInput + (opts ? `<select id="tgt-${c.id}" data-keep="tgt-${c.id}">${opts.map(([v, t]) => `<option value="${v}">${esc(t)}</option>`).join('')}</select>` : '');
    return cardHtml(c, `${tradeInputs}<div class="actions">${pickTarget}${playable ? `<button ${act && (affordable(c.cost) || (c.type === 'tech' && me().freeTech)) && (!opts || opts.length) ? '' : 'disabled'} data-play="${c.id}" data-target="${c.target || ''}">Play (1 action)</button>` : '<span class="small muted">Play it when an event strikes.</span>'}
      <button class="tiny" data-discard="${c.id}">Discard</button>${give}</div>`);
  }
  const giveBar = others.length && p.giveCards ? `<div class="row small">Roman Roads: give up to ${p.giveCards} ticked cards to
      <select id="giveCardsTo" data-keep="giveCardsTo">${others.map(o => `<option value="${o.seat}">${esc(o.name)}</option>`).join('')}</select>
      <button ${act ? '' : 'disabled'} data-givecards>Give (1 action)</button></div>` : '';
  $('handPanel').innerHTML = `<h2>Your hand (${p.hand.length}/${p.handLimit})</h2>${over ? `<p class="small bad" style="color:var(--err)">Discard down to ${p.handLimit} before you are done.</p>` : ''}${giveBar}
    <div class="cards">${cards || '<p class="muted">No cards. Pick from the queue.</p>'}</div>`;
}
$('handPanel').onclick = e => {
  const t = e.target.closest('button'); if (!t) return;
  if (t.dataset.playland) {
    const sel = $('land-' + t.dataset.playland);
    if (sel) send({ type: 'play', card: +t.dataset.playland, land: +sel.value });
  }
  else if (t.dataset.playleader) {
    const id = +t.dataset.playleader, resources = {};
    document.querySelectorAll(`[data-lres^="${id}:"]`).forEach(i => { resources[i.dataset.lres.split(':')[1]] = Math.max(0, +i.value || 0); });
    send({ type: 'play', card: id, resources });
  }
  else if (t.dataset.play) {
    const msg = { type: 'play', card: +t.dataset.play };
    const sel = $('tgt-' + t.dataset.play);
    if (t.dataset.target === 'territory') msg.territory = +sel.value;
    if (t.dataset.target === 'troops') msg.troops = Math.max(1, +($('trp-' + t.dataset.play)?.value || 1));
    if (t.dataset.target === 'player') {
      msg.to = +sel.value;
      msg.option = +($('opt-' + t.dataset.play)?.value || 0);
    }
    if (t.dataset.target === 'host') {
      msg.host = +sel.value;
      msg.option = +($('opt-' + t.dataset.play)?.value || 0);
    }
    if ($('ch-' + t.dataset.play)) msg.choice = $('ch-' + t.dataset.play).value;
    // a card that brings a person, with more than one building with a free slot: choose where they work
    const card = (me().hand || []).find(c => c.id === msg.card), free = (me().buildings || []).filter(b => b.workers < b.slots);
    if (card && card.population && free.length > 1) openGrowChoice(free, id => send({ ...msg, building: id }));
    else send(msg);
  }
  else if (t.dataset.discard) send({ type: 'discard', card: +t.dataset.discard });
  else if ('givecards' in t.dataset) {
    const cards = [...document.querySelectorAll('[data-pickgive]:checked')].map(i => +i.dataset.pickgive);
    send({ type: 'giveCards', to: +$('giveCardsTo').value, cards });
    document.querySelectorAll('[data-pickgive]').forEach(i => { i.checked = false; });
  }
};

function renderLeader() {
  const m = me(), el = $('leaderPanel');
  const pend = m.pendingLeader
    ? `<div class="small"><b>You drew a new great person.</b> Replace ${esc(m.leader.name)}?</div><div class="cards">${cardHtml(m.pendingLeader)}</div>
       <div class="row"><button data-leader="1">Replace ${esc(m.leader.name)}</button> <button class="secondary" data-leader="0">Keep ${esc(m.leader.name)}</button></div>` : '';
  el.hidden = false;
  el.innerHTML = `<h2>Your great person</h2>${m.leader ? `<div class="cards">${cardHtml(m.leader)}</div><p class="muted small">Leaves when the era ends.</p>` : '<p class="muted small">None yet. A great person you draw takes over at once.</p>'}${pend}`;
}
$('leaderPanel').onclick = e => {
  const b = e.target.closest('[data-leader]'); if (!b) return;
  send({ type: 'leader', replace: b.dataset.leader === '1' });
};

const cap = w => String(w).charAt(0).toUpperCase() + String(w).slice(1);
// A player's bonus slot (one trading card, which gives its bonus to them) and the cards its owners hold unused.
function tradeSlotHtml(o) {
  const s = state, t = o.tradeSlot;
  const card = (tr, extra, cls) => miniCard(tr.card, `<span class="mby">${esc(tr.ownerName)}</span>${extra}`, cls).replace(' data-key=', ' data-tradecard=');
  const slot = t
    ? `<div class="minibox">${card(t, '', '')}${t.owner === s.you || o.seat === s.you ? `<button class="secondary tiny" data-unplace="${t.id}" title="Takes an action">Remove</button>` : ''}</div>`
    : '<span class="slotempty">empty</span>';
  const unused = o.unused.length ? `<div class="small muted">Unused cards${o.seat === s.you ? ' (drag one into a bonus slot; onto a full slot it replaces the card for 1 action)' : ''}:</div><div class="minis">${o.unused.map(tr =>
    card(tr, '', `${o.seat === s.you ? 'draggable' : ''} ${pickedTrade === tr.id ? 'picked' : ''}`).replace('<div class="minicard', o.seat === s.you ? `<div draggable="true" data-tradedrag="${tr.id}" class="minicard` : '<div class="minicard')).join('')}</div>` : '';
  return `<div class="tradeslot ${t ? '' : 'empty'}" data-host="${o.seat}"><div class="small muted">Bonus slot:</div>${slot}</div>${unused}`;
}
let pickedTrade = null, dragTrade = null;
function placeTrade(id, host, replace) { pickedTrade = null; dragTrade = null; send({ type: replace ? 'replace' : 'place', trade: id, host }); }
document.addEventListener('dragstart', e => {
  const c = e.target.closest && e.target.closest('[data-tradedrag]'); if (!c) return;
  dragTrade = +c.dataset.tradedrag;
  e.dataTransfer.setData('text/plain', 'trade');
  e.dataTransfer.effectAllowed = 'move';
  document.querySelectorAll('.tradeslot').forEach(x => x.classList.add('ready'));
});
document.addEventListener('dragend', () => { dragTrade = null; document.querySelectorAll('.tradeslot.ready, .tradeslot.over').forEach(x => x.classList.remove('ready', 'over')); });
document.addEventListener('dragover', e => { const sl = e.target.closest && e.target.closest('.tradeslot'); if (sl && dragTrade != null) { e.preventDefault(); sl.classList.add('over'); } });
document.addEventListener('dragleave', e => { const sl = e.target.closest && e.target.closest('.tradeslot'); if (sl) sl.classList.remove('over'); });
document.addEventListener('drop', e => {
  const sl = e.target.closest && e.target.closest('.tradeslot'); if (!sl || dragTrade == null) return;
  e.preventDefault();
  placeTrade(dragTrade, +sl.dataset.host, !sl.classList.contains('empty'));   // onto a full slot: replaces its card (1 action)
});
document.addEventListener('click', e => {
  const un = e.target.closest && e.target.closest('[data-unplace]');
  if (un) return send({ type: 'unplace', trade: +un.dataset.unplace });
  const sl = e.target.closest && e.target.closest('.tradeslot');
  if (sl && pickedTrade != null) return placeTrade(pickedTrade, +sl.dataset.host, !sl.classList.contains('empty'));
  const c = e.target.closest && e.target.closest('[data-tradedrag]');
  if (c) { pickedTrade = pickedTrade === +c.dataset.tradedrag ? null : +c.dataset.tradedrag; document.querySelectorAll('[data-tradedrag].picked').forEach(x => x.classList.remove('picked')); if (pickedTrade != null) c.classList.add('picked'); }
});
function renderTeam() {
  const s = state;
  const others = s.players.filter(o => o.seat !== s.you);
  const list = s.players.map(o => `<div class="teammate ${s.phase === 'turns' && !o.done ? 'active' : ''}">
      <div class="tname">${s.phase === 'turns' ? (o.done ? '✔ ' : '▶ ') : ''}${esc(o.name)}${o.seat === s.you ? ' (you)' : ''}${room.players[o.seat]?.ai ? ' <span class="chip">AI</span>' : ''}${o.seat === s.firstPlayer ? ' <span class="chip">first</span>' : ''}${o.away ? ' <span class="chip">away</span>' : ''}</div>
      <div class="small">${resList(o.resources)}</div>
      <div class="small muted">${s.phase === 'turns' ? `<b class="${o.done || !o.actions ? 'muted' : 'al-num'}">${o.done ? 'done' : o.actions + ' action' + (o.actions === 1 ? '' : 's') + ' left'}</b> · ` : ''}Pop ${o.population} · Army ${o.army}${o.strength !== o.army ? ` (strength ${o.strength})` : ''} · <span class="handtip" data-tiphand="${o.seat}">Hand ${o.handSize}</span> · ${o.buildings.map(b => esc(b.name) + ' ' + b.workers + '/' + b.slots).join(', ')}</div>
      ${o.techs.length || o.minorWonders.length ? `<div>${o.techs.map(t => `<span class="chip"${tipAttr(t)}>${esc(t.name)}</span>`).join('')}${o.minorWonders.map(t => `<span class="chip"${tipAttr(t)}>★ ${esc(t.name)}</span>`).join('')}</div>` : ''}
      ${o.leader ? `<div class="small"><span class="chip"${tipAttr(o.leader)}>♛ ${esc(o.leader.name)}</span></div>` : ''}
      ${tradeSlotHtml(o)}
    </div>`).join('');
  $('teamPanel').innerHTML = `<h2>The tribe</h2><p class="small" style="margin:0 0 .3rem">Army ${s.players.reduce((t, o) => t + o.army, 0)} (total strength against an invasion: <b>${s.tribeStrength}</b>)</p>${list}`;
}
function renderDecks() {
  const s = state;
  const contents = Object.entries(s.eventDeckContents).map(([n, c]) => `${esc(n)}${c > 1 ? ' ×' + c : ''}`).join(', ');
  $('deckPanel').innerHTML = `<h2>Event decks</h2>
    <div class="small">Current deck: <b>${s.eventDeck}</b> cards <details><summary>What's in it</summary>${contents || 'empty'}</details></div>
    <div class="small" style="margin-top:.3rem">Future deck (face down): <b>${s.futureEvents}</b> cards; that many events are drawn when the round's events begin</div>
    <div class="small muted" style="margin-top:.3rem">Crisis cards waiting: ${s.crisisPile}</div>
    <details style="margin-top:.3rem"><summary>Past events (${s.pastEvents.length})</summary><div class="cards">${s.pastEvents.map(c => cardHtml(c)).join('')}</div></details>`;
}

function renderLog() {
  const box = $('logBox');
  const atBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 30;
  box.innerHTML = state.log.map(l => `<div class="${l.startsWith('—') ? 'round' : ''} ${l.startsWith('CRISIS') || l.startsWith('HOSTILITY') || l.includes('they invade!') ? 'crisis' : ''}">${esc(l)}</div>`).join('');
  if (atBottom || !box.dataset.seen) { box.scrollTop = box.scrollHeight; box.dataset.seen = '1'; }
}

function renderChat(chat) {
  const list = $('chatList');
  list.innerHTML = (chat || []).map(c => `<div><b>${esc(c.from)}:</b> ${esc(c.text)}</div>`).join('');
  list.scrollTop = list.scrollHeight;
}
document.querySelectorAll('.tabs button').forEach(b => b.onclick = () => {
  tab = b.dataset.tab;
  document.querySelectorAll('.tabs button').forEach(x => x.classList.toggle('on', x === b));
  $('logBox').hidden = tab !== 'log';
  $('chatBox').hidden = tab !== 'chat';
});
$('chatForm').onsubmit = e => {
  e.preventDefault();
  const t = $('chatInput').value.trim();
  if (t) send({ type: 'chat', text: t });
  $('chatInput').value = '';
};

function renderOver() {
  const s = state;
  if (!s.result) { $('over').hidden = true; return; }
  if ($('over').dataset.shown === s.result) return;
  $('over').dataset.shown = s.result;
  $('overBox').innerHTML = `<div class="result ${s.result}">${s.result === 'victory' ? 'Victory' : 'Defeat'}</div>
    <p>${esc(s.endReason)}</p>
    <p>Great wonders built: ${s.builtWonders.length ? s.builtWonders.map(w => `<span class="chip">${esc(w.name)} — ${w.victoryPoints}</span>`).join('') : 'none'}</p>
    <p>Territories held: ${s.territoryPoints} (1 point each)</p>
    <p class="result" style="font-size:1.6rem">${s.score} points</p>
    <p class="muted small">Reached the ${esc(s.era)} era in round ${s.round}.</p>
    <div class="row"><button id="closeOver">Look at the board</button><a href="./"><button class="primary">New game</button></a></div>`;
  $('over').hidden = false;
  $('closeOver').onclick = () => { $('over').hidden = true; };
}

boot();

// ---- the list of every card in the game ----
let catalogue = null;

// ------------------------------------------------------------------ keywords: hover a marked word to see its rule
let kwRe = null, kwById = {}, kwLoading = false;
const KW_ROOTS = '#game, #setupModal, #noticeModal, #lostModal, #gotModal, #starveModal, #growModal, #over, #cardsModal, #eventBackdrop';
const KW_SKIP = 'button, input, select, textarea, option, script, style, label, h1, h2, h3, .kw, .name, .nm, .type, #chat, .chat, .readylist';
async function loadKeywords() {
  if (kwRe || kwLoading) return;
  kwLoading = true;
  try {
    if (!catalogue) catalogue = await (await fetch(API + '/cards')).json();
    const words = [];
    for (const k of catalogue.keywords || []) for (const m of k.match) { kwById[m.toLowerCase()] = k; words.push(m); }
    words.sort((a, b) => b.length - a.length);
    if (words.length) kwRe = new RegExp('\\b(' + words.map(w => w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('|') + ')\\b', 'gi');
    applyKeywords();
  } catch (e) { /* the rules boxes are a bonus: the game works without them */ }
  kwLoading = false;
}
function applyKeywords() {
  if (!kwRe) return loadKeywords();
  const seen = new Map();                                   // the first appearance of a word in each card or panel is marked
  document.querySelectorAll(KW_ROOTS).forEach(root => {
    if (root.hidden) return;
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    const nodes = [];
    for (let n = walker.nextNode(); n; n = walker.nextNode()) if (n.nodeValue.trim() && !n.parentElement.closest(KW_SKIP)) nodes.push(n);
    for (const node of nodes) {
      const box = node.parentElement.closest('.cardx, .panel, .catalog > div, .card') || root;
      if (!seen.has(box)) seen.set(box, new Set([...box.querySelectorAll('.kw')].map(e => e.dataset.kw)));   // safe to run twice
      const done = seen.get(box);
      const text = node.nodeValue;
      kwRe.lastIndex = 0;
      let last = 0, m, frag = null;
      while ((m = kwRe.exec(text))) {
        const k = kwById[m[1].toLowerCase()];
        if (!k || done.has(k.id)) continue;
        done.add(k.id);
        frag = frag || document.createDocumentFragment();
        frag.append(text.slice(last, m.index));
        const span = document.createElement('span');
        span.className = 'kw'; span.dataset.kw = k.id; span.textContent = m[1];
        frag.append(span);
        last = m.index + m[1].length;
      }
      if (frag) { frag.append(text.slice(last)); node.replaceWith(frag); }
    }
  });
}
const kwTip = document.createElement('div');
kwTip.className = 'kwtip'; kwTip.hidden = true;
document.body.appendChild(kwTip);
function showKw(el) {
  const k = (catalogue?.keywords || []).find(x => x.id === el.dataset.kw);
  if (!k) return;
  kwTip.className = 'kwtip';
  kwTip.innerHTML = `<b>${esc(k.name)}</b><div>${esc(k.text)}</div>`;
  kwTip.hidden = false;
  placeTip(el);
}
// hover boxes: a card (techs, bonuses, wonders, great people), where a resource per round comes from, where actions come from
const TIP = '.kw, [data-tipcard], [data-tipsrc], [data-tipactions], [data-tiphand]';
function showTip(el) {
  if (el.classList.contains('kw')) return showKw(el);
  let html = '', wide = false;
  if (el.dataset.tipcard != null) {
    const c = tipCards[+el.dataset.tipcard];
    if (!c) return;
    html = cardHtml(c); wide = true;
  } else if (el.dataset.tiphand != null) {
    const o = state.players[+el.dataset.tiphand], hand = (o && o.hand) || [];
    html = `<b>${esc(o.name)}'s hand (${hand.length})</b>` + (hand.length ? hand.map(c => `<div class="handrow"><b>${esc(c.name)}</b> <span class="muted small">${esc(c.type === 'leader' ? 'great person' : c.type.replace('_', ' '))}${c.cost ? ' · ' + resList(c.cost) : ''}</span><div class="small">${esc(c.text)}</div></div>`).join('') : '<div class="muted small">No cards.</div>');
    wide = true;
  } else {
    const rows = el.dataset.tipactions != null ? me().actionSources : (me().incomeSources || {})[el.dataset.tipsrc];
    const title = el.dataset.tipactions != null ? 'Where your actions come from' : 'Where it comes from: ' + el.dataset.tipsrc;
    if (!rows || !rows.length) return;
    const total = rows.reduce((a, r) => a + r.n, 0);
    html = `<b>${esc(title)}</b>${rows.map(r => `<div class="srcrow"><span>${esc(r.from)}</span><span class="${r.n < 0 ? 'bad' : ''}">${r.n > 0 ? '+' : ''}${r.n}</span></div>`).join('')}<div class="srcrow total"><span>Total</span><span>${total > 0 ? '+' : ''}${total}</span></div>`;
  }
  kwTip.className = 'kwtip' + (wide ? ' cardtip' : '');
  kwTip.innerHTML = html;
  kwTip.hidden = false;
  placeTip(el);
}
function placeTip(el) {
  const r = el.getBoundingClientRect(), w = kwTip.offsetWidth, h = kwTip.offsetHeight;
  kwTip.style.left = Math.max(6, Math.min(innerWidth - w - 6, r.left + r.width / 2 - w / 2)) + 'px';
  kwTip.style.top = (r.bottom + h + 10 > innerHeight ? Math.max(6, r.top - h - 8) : r.bottom + 6) + 'px';
}
document.addEventListener('mouseover', e => { const el = e.target.closest?.(TIP); if (el) showTip(el); });
document.addEventListener('mouseout', e => { if (e.target.closest?.(TIP)) kwTip.hidden = true; });
document.addEventListener('click', e => { const el = e.target.closest?.(TIP); if (el) showTip(el); else kwTip.hidden = true; });

async function openAllCards() {
  const box = $('cardsBox');
  $('cardsModal').hidden = false;
  box.innerHTML = '<p class="muted">Loading…</p>';
  try {
    if (!catalogue) catalogue = await (await fetch(API + '/cards')).json();
  } catch (e) { box.innerHTML = '<p class="bad">Could not load the cards.</p>'; return; }
  const cost = c => c ? Object.entries(c).filter(([, v]) => v).map(([k, v]) => v + ' ' + k).join(', ') : '';
  const artId = art => art ? art.replace(/^cards\//, '').replace(/\.jpg$/, '') : null;
  const artTools = (art, dflt) => isAdmin && art ? `<div class="arttools" data-artid="${artId(art)}" data-default="${dflt || DEFAULT_POS}"><span class="small muted">Picture:</span>
      <button class="tiny" data-artmove="0,-10" title="Show more of the top">↑</button><button class="tiny" data-artmove="0,10" title="Show more of the bottom">↓</button>
      <button class="tiny" data-artmove="-10,0" title="Show more of the left">←</button><button class="tiny" data-artmove="10,0" title="Show more of the right">→</button>
      <button class="tiny" data-artmove="reset" title="Back to the default">Reset</button><span class="small muted artpos">${esc(artPos[artId(art)] || dflt || DEFAULT_POS)}</span></div>` : '';
  const item = (name, meta, text, art, dflt, req) => `<div${art || req ? ` class="${[art ? 'hasart' : '', req ? 'required' : ''].filter(Boolean).join(' ')}"${art ? ` style="--art:url('${art}')"` : ''}` : ''}${req ? ' title="Required: always in the era deck"' : ''}><div class="nm">${esc(name)}</div><div class="meta">${esc(meta)}</div><div>${esc(text || '')}</div>${artTools(art, dflt)}</div>`;
  const group = (title, kinds, era) => {
    const list = catalogue.cards.filter(c => kinds.includes(c.type) && (era === undefined || (c.eraCopies || {})[era] > 0 || (era === '' && !Object.keys(c.eraCopies || {}).length)));
    const copiesIn = c => era ? (c.eraCopies || {})[era] || 0 : c.copies || 0;
    const total = list.reduce((a, c) => a + copiesIn(c), 0);
    return list.length ? `<h3>${title} (${list.length} different, ${total} copies in all)</h3><div class="catalog">${list.map(c =>
      item(c.name, [c.type === 'leader' ? 'great person' : c.type.replace('_', ' '), c.era, cost(c.cost) && 'cost ' + cost(c.cost), c.minPlayers && c.minPlayers + '+ players only', copiesIn(c) > 0 && `${copiesIn(c)} ${copiesIn(c) === 1 ? "copy" : "copies"} in ${era ? 'this era\'s' : 'the'} card list`].filter(Boolean).join(' · '), c.text, c.art, c.type === 'leader' ? '50% 0%' : null, c.type === 'tech' && c.required)).join('')}</div>` : '';
  };
  const types = [...new Set(catalogue.cards.map(c => c.type))].filter(t => t !== 'great_wonder');
  const names = { leader: 'Great people', era_trigger: 'End-of-era cards', hostility: 'Hostility cards', tech: 'Techs', action: 'Actions', response: 'Responses', minor_wonder: 'Minor wonders', great_wonder: 'Great wonders', city_state: 'City states', event: 'Events' };
  const nice = k => names[k] || k;
  const per = x => !x ? '-' : [x.base ? String(x.base) : '', x.perPlayer ? (x.perPlayer === 1 ? 'X' : x.perPlayer + 'X') : ''].filter(Boolean).join(' + ') || '0';
  const eraNames = catalogue.counts[0].eras.map(e => e.era);
  const totals = { different: 0, eras: eraNames.map(() => 0) };
  const countRows = catalogue.counts.map(c => {
    totals.different += c.different;
    c.eras.forEach((e, i) => totals.eras[i] += e.copies);
    return `<tr><td>${nice(c.kind)}</td><td>${c.different}</td>${c.eras.map(e => `<td>${e.copies}</td>`).join('')}<td>${per(c.deck)}</td></tr>`;
  }).join('');
  const countTable = `<h3>Number of cards</h3><table class="counts"><tr><th>Kind</th><th>Different cards</th>${eraNames.map(n => `<th>${esc(n)} list</th>`).join('')}<th>In each deck (X = players)</th></tr>
    ${countRows}<tr class="total"><td>Total</td><td>${totals.different}</td>${totals.eras.map(n => `<td>${n}</td>`).join('')}<td>${per({ base: catalogue.counts.reduce((a, c) => a + (c.deck ? c.deck.base : 0), 0), perPlayer: catalogue.counts.reduce((a, c) => a + (c.deck ? c.deck.perPlayer : 0), 0) })}</td></tr></table>
    <p class="muted small">"List" is how many cards each era's list holds (copies counted); every deck draws its set number of each kind from that list. Lands (${catalogue.lands.length}) are a separate deck.</p>`;
  const eraKeys = [...eraNames, ...(catalogue.cards.some(c => c.type !== 'great_wonder' && !Object.keys(c.eraCopies || {}).length) ? [''] : [])];
  const eraSections = eraKeys.map(era => `<h2 class="eraHead">${esc(era || 'Cards outside the eras')}</h2>${types.map(t => group(nice(t), [t], era)).join('')}`).join('');
  box.innerHTML = `<div class="row"><h2 style="margin:0">All cards</h2>${isAdmin ? '<button data-exportart title="Admin: download where every card picture sits, to send for review">Export settings</button>' : ''}<button data-close style="margin-left:auto">Close</button></div>
    ${countTable}
    ${eraSections}
    <h3>Lands (${catalogue.lands.length})</h3><div class="catalog">${catalogue.lands.map(l => item(l.name, l.special ? 'special land' : 'land', l.text)).join('')}</div>
    <h3>Great wonders (${catalogue.wonders.length})</h3><div class="catalog">${catalogue.wonders.map(w => item(w.name, [w.era, "1 copy"].filter(Boolean).join(' · '), w.text, w.art)).join('')}</div>`;
}
$('cardsBox').addEventListener('click', async e => {
  const exp = e.target.closest('[data-exportart]');
  if (exp) {
    const blob = new Blob([JSON.stringify(artPos, null, 2)], { type: 'application/json' });
    const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = 'art-positions.json'; a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 2000);
    return;
  }
  const b = e.target.closest('[data-artmove]');
  if (!b || !isAdmin) return;
  const box = b.closest('.arttools'), id = box.dataset.artid;
  let pos;
  if (b.dataset.artmove !== 'reset') {
    const [x, y] = (artPos[id] || box.dataset.default).split(' ').map(v => parseFloat(v));
    const [dx, dy] = b.dataset.artmove.split(',').map(Number);
    pos = Math.min(100, Math.max(0, x + dx)) + '% ' + Math.min(100, Math.max(0, y + dy)) + '%';
  } else pos = '';
  try {
    const r = await fetch(`${API}/art/${id}`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ position: pos }) });
    if (!r.ok) return toast((await r.json().catch(() => ({}))).error || 'Could not save.');
    artPos = await r.json(); applyArtPositions();
    box.querySelector('.artpos').textContent = artPos[id] || box.dataset.default;
  } catch (err) { toast('Could not save.'); }
});
$('allCards').onclick = async () => { await openAllCards(); applyKeywords(); };
$('gameLog').onclick = async () => {
  try {
    const r = await fetch(`${API}/rooms/${code}/gamelog?token=${encodeURIComponent(token)}`);
    if (!r.ok) return toast((await r.json().catch(() => ({}))).error || 'No game log yet.');
    const url = URL.createObjectURL(await r.blob());
    const a = document.createElement('a');
    a.href = url; a.download = `dawn-game-${code}.json`;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 5000);
  } catch (e) { toast('Could not download the log.'); }
};
$('cardsModal').onclick = e => { if (e.target === $('cardsModal') || e.target.closest('[data-close]')) $('cardsModal').hidden = true; };

$('adminLogs').onclick = async () => {
  try {
    const r = await fetch(`${API}/admin/gamelogs/download`);
    if (!r.ok) return toast((await r.json().catch(() => ({}))).error || 'Could not fetch the logs.');
    const url = URL.createObjectURL(await r.blob());
    const a = document.createElement('a');
    a.href = url; a.download = 'dawn-game-logs.zip';
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 5000);
    toast('Downloaded. The saved logs are now deleted from the server.', true);
  } catch (e) { toast('Could not fetch the logs.'); }
};

setupLangSelect();

