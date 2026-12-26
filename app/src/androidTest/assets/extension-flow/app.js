// Disposable test package. Use a fixed month so changes to the device clock are immaterial.
const el = id => document.getElementById(id);
const db = Evolia.storage;
el('app').innerHTML = `
  <select id="type"><option>in</option><option>out</option></select>
  <input id="amount" type="number" step="0.01">
  <input id="category"><input id="date"><input id="note">
  <button id="save">+</button>
  <output id="totals"></output><ol id="history"></ol>
`;
async function render() {
  const rows = [];
  for (let page = 1; ; page++) {
    const result = await db.listEntries('records', page, 100);
    rows.push(...result.items);
    if (rows.length >= result.total || !result.items.length) break;
  }
  let income = 0, expense = 0;
  const history = el('history');
  history.replaceChildren();
  for (const {id, data} of rows) {
    if (data.date.startsWith('2026-12-')) {
      if (data.type === 'in') income += data.amount;
      else expense += data.amount;
    }
    const li = document.createElement('li');
    li.dataset.key = id;
    li.textContent = [data.date, data.type, data.category, data.amount, data.note].join(' ');
    const remove = document.createElement('button');
    remove.textContent = '-';
    remove.onclick = async () => {
      if (await db.delete('records', id)) await render();
    };
    li.append(remove);
    history.append(li);
  }
  el('totals').textContent = [income, expense, income - expense].map(n => n.toFixed(2)).join('/');
}
el('save').onclick = async () => {
  const record = {};
  for (const key of ['type', 'category', 'date', 'note']) record[key] = el(key).value;
  record.amount = Number(el('amount').value);
  await db.insert('records', record);
  await render();
};
render();
