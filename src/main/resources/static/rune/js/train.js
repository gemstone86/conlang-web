'use strict';
// Root and Rune: the Training tab. Words from the dictionary are shown in a random order on the left;
// drag each one onto its meaning on the right (or tap a word, then tap a meaning). Shares one scope with the other files in js/.
const TR = { n: 10, items: [], meanings: [], placed: {}, picked: null, checked: false, started: false, stats: { right: 0, total: 0 } };

function trShuffle(a) {
  a = a.slice();
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
  return a;
}
/** Pick n different words that have a gloss and a form (no two with the same gloss or the same form, no lost words). */
function trPick(n) {
  const seenG = new Set(), seenF = new Set(), pool = [];
  for (const w of trShuffle(S.words || [])) {
    if (w.lost_year != null || !w.gloss) continue;
    const f = String(w.form || '').trim(), g = String(w.gloss).trim();
    if (!f || !g || seenG.has(g.toLowerCase()) || seenF.has(f)) continue;
    if (TR.onlyOwn && w.inherited) continue;
    seenG.add(g.toLowerCase()); seenF.add(f); pool.push({ id: w.id, form: f, gloss: g, pos: w.pos || '' });
    if (pool.length >= n) break;
  }
  return pool;
}
function trNew() {
  TR.items = trPick(TR.n);
  TR.meanings = trShuffle(TR.items);          // the right-hand column, in its own random order
  TR.order = trShuffle(TR.items);             // the left-hand column
  TR.placed = {}; TR.picked = null; TR.checked = false; TR.started = true;
}
function trPlace(wordId, meaningId) {
  if (TR.checked) return;
  for (const k of Object.keys(TR.placed)) if (TR.placed[k] === wordId) delete TR.placed[k];   // a word sits in one place only
  if (meaningId != null) TR.placed[meaningId] = wordId;   // whatever was there goes back to the left
  TR.picked = null; trDraw();
}
function trDraw() {
  const box = $('#trbox'); if (!box) return;
  const used = new Set(Object.values(TR.placed)), left = TR.order.filter(w => !used.has(w.id));
  const done = Object.keys(TR.placed).length === TR.items.length;
  const ok = m => TR.placed[m.id] === m.id;
  box.innerHTML = `<div class="trgrid">
    <div class="trcol" id="trleft" data-drop="back"><h4>Words</h4>${left.map(w => `<div class="trword form ${TR.picked === w.id ? 'picked' : ''}" draggable="true" data-w="${w.id}">${esc(w.form)}</div>`).join('') || '<p class="muted small">All placed.</p>'}</div>
    <div class="trcol"><h4>Meanings</h4>${TR.meanings.map(m => {
      const wid = TR.placed[m.id], w = wid != null ? TR.items.find(x => x.id === wid) : null;
      const cls = TR.checked ? (ok(m) ? 'right' : 'wrong') : '';
      return `<div class="trrow ${cls}"><div class="trmean">${esc(m.gloss)}${m.pos ? ` <span class="small muted">${esc(m.pos)}</span>` : ''}</div>
        <div class="trslot ${w ? 'full' : ''}" data-slot="${m.id}">${w ? `<div class="trword form ${TR.picked === w.id ? 'picked' : ''}" draggable="${!TR.checked}" data-w="${w.id}">${esc(w.form)}</div>` : '<span class="muted small">drop here</span>'}</div>
        ${TR.checked && !ok(m) ? `<div class="small trans">→ <span class="form">${esc(m.form)}</span></div>` : ''}</div>`;
    }).join('')}</div></div>
    <div class="row" style="margin-top:.7rem">
      ${TR.checked ? `<strong>${TR.items.filter(m => TR.placed[m.id] === m.id).length} / ${TR.items.length} right</strong> <button class="primary" data-act="trAgain">New words</button>`
        : `<button class="primary" data-act="trCheck" ${done ? '' : 'disabled'}>Check answers</button> <button data-act="trAgain">Skip: new words</button>`}
    </div>`;
}
TAB.train = async function () {
  if (!S.words || !S.words.length) S.words = await api('GET', base() + '/words');
  if (!TR.started || TR.lang !== S.lang.id) { TR.lang = S.lang.id; trNew(); }
  const few = TR.items.length < TR.n ? `<p class="muted small">Only ${TR.items.length} suitable words in this language.</p>` : '';
  return `<div class="card"><p class="muted small">Drag each word onto its meaning (or tap a word, then tap a meaning). Drag a placed word back to the left to take it away.</p>
    <div class="row"><label style="display:inline;margin:0">Words</label>
      <select data-trn="1">${[5, 10, 15, 20, 30].map(n => `<option ${n === TR.n ? 'selected' : ''}>${n}</option>`).join('')}</select>
      <label style="display:inline;margin:0 0 0 10px"><input type="checkbox" data-trown="1" ${TR.onlyOwn ? 'checked' : ''}> Only words coined in this language</label></div>${few}
    <div id="trbox"></div></div>`;
};
AFTER.train = trDraw;
Object.assign(A, {
  trCheck: () => { TR.checked = true; TR.picked = null; trDraw(); },
  trAgain: () => { trNew(); trDraw(); }
});

// ---- drag and drop, and tap to place ----
document.addEventListener('dragstart', e => {
  const w = e.target.closest && e.target.closest('.trword'); if (!w) return;
  e.dataTransfer.setData('text/plain', w.dataset.w); e.dataTransfer.effectAllowed = 'move';
});
document.addEventListener('dragover', e => { if (e.target.closest && e.target.closest('[data-slot],[data-drop]') && !TR.checked) { e.preventDefault(); e.target.closest('[data-slot],[data-drop]').classList.add('over'); } });
document.addEventListener('dragleave', e => { const t = e.target.closest && e.target.closest('[data-slot],[data-drop]'); if (t) t.classList.remove('over'); });
document.addEventListener('drop', e => {
  const t = e.target.closest && e.target.closest('[data-slot],[data-drop]'); if (!t || TR.checked) return;
  e.preventDefault(); t.classList.remove('over');
  const id = Number(e.dataTransfer.getData('text/plain')); if (!id) return;
  trPlace(id, t.dataset.slot != null ? Number(t.dataset.slot) : null);
});
document.addEventListener('click', e => {
  if (!e.target.closest || !$('#trbox') || TR.checked) return;
  const w = e.target.closest('.trword'), slot = e.target.closest('[data-slot]');
  if (w) { TR.picked = TR.picked === Number(w.dataset.w) ? null : Number(w.dataset.w); trDraw(); }
  else if (slot && TR.picked != null) trPlace(TR.picked, Number(slot.dataset.slot));
  else if (e.target.closest('[data-drop]') && TR.picked != null) trPlace(TR.picked, null);
});
document.addEventListener('change', e => {
  if (e.target.dataset && e.target.dataset.trn) { TR.n = Number(e.target.value); trNew(); renderPanel(); }
  if (e.target.dataset && e.target.dataset.trown) { TR.onlyOwn = e.target.checked; trNew(); renderPanel(); }
});
