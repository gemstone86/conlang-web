'use strict';
// Root and Rune: the Names tab. Every language has a naming culture (how names work, name patterns) and a list of names.
// Shares one scope with the other files in js/.
const NM = { data: null, edit: null, sugg: [], full: [], year: '' };
const NAME_KINDS = ['given', 'family', 'epithet', 'place', 'title', 'other'];
const NAME_GENDERS = ['any', 'masculine', 'feminine', 'neutral'];
const nmPick = a => a[Math.floor(Math.random() * a.length)];
const nmCap = s => s ? s.charAt(0).toUpperCase() + s.slice(1) : s;

/** Fill a pattern such as "{given} {family}" with random names from the list; a kind with no names stays as {kind}. */
function nmFill(pattern, gender) {
  const names = NM.data.names;
  return pattern.replace(/\{(\w+)\}/g, (all, kind) => {
    kind = kind.toLowerCase();
    let pool = names.filter(n => n.kind === kind && n.exists !== false);
    if (kind === 'given' && gender !== 'any') {
      const fit = pool.filter(n => n.gender === gender || n.gender === 'any' || n.gender === 'neutral');
      if (fit.length) pool = fit;
    }
    if (!pool.length) return all;
    const n = nmPick(pool); return n.shown || n.name;
  });
}
function nmPatterns() {
  return String(NM.data.culture.patterns || '').split(/\r?\n/).map(t => t.trim()).filter(Boolean);
}
function nmDrawGenerated() {
  const box = $('#nm_full'); if (!box) return;
  box.innerHTML = NM.full.length ? '<ul>' + NM.full.map(t => `<li class="form">${esc(t)}</li>`).join('') + '</ul>' : '';
  const sb = $('#nm_sugg'); if (!sb) return;
  sb.innerHTML = NM.sugg.length ? '<table><tr><th>Name</th><th>Built from</th><th></th></tr>' + NM.sugg.map((x, i) =>
    `<tr><td class="form"><strong>${esc(x.name)}</strong></td><td class="small">${esc(x.meaning)}</td><td>${canEdit() ? `<button data-act="nmSaveSugg" data-i="${i}">Add to names</button>` : ''}</td></tr>`).join('') + '</table>' : '';
}

TAB.names = async function () {
  const yr = String(NM.year).trim();
  NM.data = await api('GET', base() + '/names' + (yr !== '' ? '?year=' + encodeURIComponent(yr) : ''));
  const c = NM.data.culture, ed = canEdit();
  const e = NM.edit ? NM.data.names.find(n => n.id === NM.edit) : null;
  const byKind = NAME_KINDS.map(k => [k, NM.data.names.filter(n => n.kind === k)]).filter(([, l]) => l.length);
  const opts = (list, cur) => list.map(x => `<option ${x === cur ? 'selected' : ''}>${x}</option>`).join('');
  return `<div class="card"><h3>Naming culture of ${esc(S.lang.name)}</h3>
    <p class="muted small">How do the people of this language name themselves and each other? Who gives a name, when, and after what; whether there are family names, patronymics, clan names, epithets earned later in life, names that are forbidden or secret.</p>
    <textarea id="nm_desc" rows="6" ${ed ? '' : 'readonly'} placeholder="e.g. A child gets a name from the season of its birth. At adulthood it earns an epithet from its first deed…">${esc(c.description)}</textarea>
    <label class="small muted">Name patterns: one per line, built from <code>{given}</code> <code>{family}</code> <code>{epithet}</code> <code>{place}</code> <code>{title}</code> <code>{other}</code></label>
    <textarea id="nm_pat" rows="3" ${ed ? '' : 'readonly'} placeholder="{given} {family}&#10;{given} the {epithet}&#10;{given} of {place}">${esc(c.patterns)}</textarea>
    <label class="small muted">Notes (taboos, exceptions, examples)</label>
    <textarea id="nm_notes" rows="3" ${ed ? '' : 'readonly'}>${esc(c.notes)}</textarea>
    ${ed ? '<div class="row"><button class="primary" data-act="nmSaveCulture">Save culture</button></div>' : ''}</div>

    <div class="card"><h3>Make names</h3>
    <div class="row"><strong>Full names</strong> from the patterns and the names below:
      <select id="nm_g">${opts(['any', 'masculine', 'feminine'], 'any')}</select>
      <select id="nm_n">${[5, 10, 20].map(n => `<option>${n}</option>`).join('')}</select>
      <button data-act="nmFull">Make full names</button></div>
    <div id="nm_full"></div>
    <div class="row"><strong>New names from the dictionary</strong>: one or two random words joined into a name.
      <select id="nm_sk">${opts(NAME_KINDS, 'given')}</select>
      <select id="nm_sp"><option value="">any word type</option><option>noun</option><option>adjective</option><option>verb</option></select>
      <button data-act="nmSuggest">Suggest</button></div>
    <div id="nm_sugg"></div></div>

    <div class="card"><h3>${e ? 'Edit name' : 'Add a name'}</h3>
    ${ed ? `<div class="row"><input id="nm_name" placeholder="name" size="20" value="${esc(e ? e.name : '')}">
      <select id="nm_kind">${opts(NAME_KINDS, e ? e.kind : 'given')}</select><select id="nm_gender">${opts(NAME_GENDERS, e ? e.gender : 'any')}</select>
      <input id="nm_mean" placeholder="meaning" size="22" value="${esc(e && e.meaning || '')}"><input id="nm_nnotes" placeholder="notes" size="26" value="${esc(e && e.notes || '')}">
      <label style="display:inline" title="A frozen name is never changed by the language's sound changes. Untick it to let the name evolve like a word."><input type="checkbox" id="nm_frozen" ${e && !e.frozen ? '' : 'checked'}> frozen</label>
      <label style="display:inline" title="The year the name was coined; an unfrozen name starts changing from then">coined <input id="nm_year" size="5" value="${e ? e.year : 0}"></label>
      <button class="primary" data-act="nmSave">${e ? 'Save' : 'Add'}</button>${e ? '<button data-act="nmCancel">Cancel</button>' : ''}</div>
      ${e ? '' : `<details><summary class="small">Add several at once</summary>
      <p class="muted small">One per line: <code>name; kind; gender; meaning</code> (only the name is required; kind is given, family, epithet, place, title or other).</p>
      <textarea id="nm_bulk" rows="5"></textarea><div class="row"><button data-act="nmBulk">Add them</button></div></details>`}` : '<p class="muted">Editors only.</p>'}</div>

    <h3>Names (${NM.data.names.length})</h3>
    <div class="row small"><label style="display:inline">Show the names in year</label> <input id="nm_showyear" size="6" placeholder="as written" value="${esc(String(NM.year))}" data-nmyear="1"> <span class="muted">Frozen names stay as they are; unfrozen ones follow the language's sound changes up to that year.</span></div>` + (byKind.length ? byKind.map(([k, l]) => `<h4>${k} names</h4><table><tr><th>Name</th><th>Gender</th><th>Meaning</th><th>Frozen</th><th>Notes</th><th></th></tr>` +
      l.map(n => `<tr><td class="form"><strong>${esc(n.exists === false ? n.name : (n.shown || n.name))}</strong>${n.exists === false ? ' <span class="small muted">(not coined yet in ' + esc(String(NM.year)) + ')</span>' : ''}${n.shown && n.shown !== n.name ? ` <span class="small muted">← ${esc(n.name)}</span>` : ''}${sayBtn ? sayBtn(n.shown || n.name, S.lang.id) : ''}</td><td>${n.gender === 'any' ? '' : esc(n.gender)}</td><td>${esc(n.meaning || '')}</td><td><input type="checkbox" data-nmfreeze="${n.id}" ${n.frozen ? 'checked' : ''} ${ed ? '' : 'disabled'} title="Frozen: the name is never sound-changed. Untick to let it evolve (coined in year ${n.year})."></td><td class="small muted">${esc(n.notes || '')}</td>
      <td>${ed ? `<button data-act="nmEdit" data-id="${n.id}">Edit</button> <button class="danger" data-act="nmDel" data-id="${n.id}">✕</button>` : ''}</td></tr>`).join('') + '</table>').join('') : '<p class="muted">No names yet.</p>');
};
AFTER.names = nmDrawGenerated;

Object.assign(A, {
  nmSaveCulture: async () => {
    await api('PUT', base() + '/names/culture', { description: val('nm_desc'), patterns: val('nm_pat'), notes: val('nm_notes') });
    say('Naming culture saved.'); await renderPanel();
  },
  nmSave: async () => {
    const yr = val('nm_year').trim();
    if (yr !== '' && !/^-?\d+$/.test(yr)) { say('The year must be a whole number.', true); return; }
    const body = { name: val('nm_name'), kind: val('nm_kind'), gender: val('nm_gender'), meaning: val('nm_mean'), notes: val('nm_nnotes'), frozen: $('#nm_frozen').checked, year: yr === '' ? 0 : Number(yr) };
    if (NM.edit) await api('PUT', '/rune/api/names/' + NM.edit, body); else await api('POST', base() + '/names', body);
    say(NM.edit ? 'Saved.' : 'Added.'); NM.edit = null; await renderPanel();
  },
  nmEdit: async d => { NM.edit = Number(d.id); await renderPanel(); window.scrollTo({ top: 0, behavior: 'smooth' }); },
  nmCancel: async () => { NM.edit = null; await renderPanel(); },
  nmDel: async d => { await api('DELETE', '/rune/api/names/' + d.id); await renderPanel(); },
  nmBulk: async () => {
    const r = await api('POST', base() + '/names/bulk', { text: val('nm_bulk') });
    say('Added ' + r.added.length + '.' + (r.onList.length ? ' Already there: ' + r.onList.join(', ') + '.' : '') + (r.bad.length ? ' Not added: ' + r.bad.join(' | ') + '.' : ''), !r.added.length && r.bad.length > 0);
    await renderPanel();
  },
  nmFull: () => {
    const pats = nmPatterns();
    if (!pats.length) { say('Write at least one name pattern in the culture first, e.g. {given} {family}.', true); return; }
    const n = Number(val('nm_n')) || 10, g = val('nm_g');
    NM.full = Array.from({ length: n }, () => nmFill(nmPick(pats), g === 'any' ? nmPick(['masculine', 'feminine']) : g));
    nmDrawGenerated();
  },
  nmSuggest: async () => {
    if (!S.words || !S.words.length) S.words = await api('GET', base() + '/words');
    const pos = val('nm_sp'), kind = val('nm_sk');
    const pool = S.words.filter(w => w.lost_year == null && w.gloss && w.form && (!pos || (w.pos || '').toLowerCase().startsWith(pos)));
    if (pool.length < 2) { say('Not enough words in the dictionary to build names from.', true); return; }
    const have = new Set(NM.data.names.map(n => n.name.toLowerCase())), out = [], seen = new Set();
    for (let tries = 0; tries < 200 && out.length < 8; tries++) {
      const parts = Math.random() < 0.55 ? [nmPick(pool), nmPick(pool)] : [nmPick(pool)];
      const name = nmCap(parts.map(w => String(w.form).trim()).join(''));
      if (name.length < 3 || name.length > 16 || have.has(name.toLowerCase()) || seen.has(name.toLowerCase())) continue;
      seen.add(name.toLowerCase());
      out.push({ name, kind, meaning: parts.map(w => w.gloss).join(' + ') });
    }
    NM.sugg = out; nmDrawGenerated();
  },
  nmSaveSugg: async d => {
    const x = NM.sugg[Number(d.i)]; if (!x) return;
    await api('POST', base() + '/names', { name: x.name, kind: x.kind, gender: 'any', meaning: x.meaning });
    NM.sugg.splice(Number(d.i), 1); say('Added “' + x.name + '”.'); await renderPanel();
  }
});

document.addEventListener('change', async e => {
  const d = e.target.dataset || {};
  if (d.nmyear !== undefined) {
    const v = e.target.value.trim();
    if (v !== '' && !/^-?\d+$/.test(v)) { say('The year must be a whole number.', true); return; }
    NM.year = v; await renderPanel();
  }
  if (d.nmfreeze !== undefined) {
    const n = NM.data.names.find(x => x.id === Number(d.nmfreeze)); if (!n) return;
    await api('PUT', '/rune/api/names/' + n.id, { name: n.name, kind: n.kind, gender: n.gender, meaning: n.meaning, notes: n.notes, frozen: e.target.checked, year: n.year });
    await renderPanel();
  }
});
