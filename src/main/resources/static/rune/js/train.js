'use strict';
// Root and Rune: the Training tab. Words from the dictionary are shown in a random order on the left;
// drag each one onto its meaning on the right (or tap a word, then tap a meaning). Shares one scope with the other files in js/.
const TR = { n: 10, years: {}, items: [], meanings: [], placed: {}, picked: null, checked: false, started: false, stats: { right: 0, total: 0 } };

function trShuffle(a) {
  a = a.slice();
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
  return a;
}
/** Fetch n words that exist in the chosen year (empty year = the language as it is now), with the forms they have then. */
async function trNew() {
  const y = String(TR.years[S.lang.id] ?? '').trim();
  const r = await api('GET', base() + '/train?n=' + TR.n + (y !== '' ? '&year=' + encodeURIComponent(y) : '') + (TR.onlyOwn ? '&own=true' : ''));
  TR.items = (r.words || []).map(w => ({ id: w.id, form: w.form, gloss: w.gloss, pos: w.pos || '' }));
  TR.available = r.available || 0;
  TR.meanings = trShuffle(TR.items);          // the right-hand column, in its own random order
  TR.order = trShuffle(TR.items);             // the left-hand column
  TR.placed = {}; TR.picked = null; TR.checked = false; TR.started = true; TR.lang = S.lang.id;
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
  if (!TR.started || TR.lang !== S.lang.id) await trNew();
  const y = TR.years[S.lang.id] ?? '';
  const note = !TR.items.length ? `<p class="muted small">No words exist in ${y === '' ? 'this language' : 'year ' + esc(y)}.</p>`
    : TR.items.length < TR.n ? `<p class="muted small">Only ${TR.items.length} words ${y === '' ? 'are' : 'exist in year ' + esc(y) + ' and are'} available.</p>` : '';
  return `<div class="card"><p class="muted small">Drag each word onto its meaning (or tap a word, then tap a meaning). Drag a placed word back to the left to take it away.
    Give a <strong>year</strong> to train on the words as they were then: only words that existed that year, in the form they had after the sound changes up to it. Leave it empty for the language as it is now.</p>
    <div class="row"><label style="display:inline;margin:0">Year</label> <input id="tr_year" data-tryear="1" size="7" placeholder="now" value="${esc(y)}">
      <label style="display:inline;margin:0 0 0 10px">Words</label>
      <select data-trn="1">${[5, 10, 15, 20, 30].map(n => `<option ${n === TR.n ? 'selected' : ''}>${n}</option>`).join('')}</select>
      <label style="display:inline;margin:0 0 0 10px"><input type="checkbox" data-trown="1" ${TR.onlyOwn ? 'checked' : ''}> Only words coined in this language</label></div>${note}
    <div id="trbox"></div></div>`;
};
AFTER.train = trDraw;
Object.assign(A, {
  trCheck: () => { TR.checked = true; TR.picked = null; trDraw(); },
  trAgain: async () => { await trNew(); trDraw(); }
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
document.addEventListener('change', async e => {
  const d = e.target.dataset || {};
  if (d.trn) { TR.n = Number(e.target.value); await trNew(); renderPanel(); }
  if (d.trown) { TR.onlyOwn = e.target.checked; await trNew(); renderPanel(); }
  if (d.tryear) {
    const v = e.target.value.trim();
    if (v !== '' && !/^-?\d+$/.test(v)) { say('The year must be a whole number.', true); return; }
    TR.years[S.lang.id] = v; await trNew(); renderPanel();
  }
});
