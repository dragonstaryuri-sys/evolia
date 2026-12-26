function range(input) {
  if (input.start > input.end) throw Error('fixture-range-detail');
  const rows = [];
  for (let page = 1; ; page++) {
    const result = evolia.storage.listEntries('records',page,100);
    rows.push(...result.items);
    if (rows.length >= result.total || !result.items.length) break;
  }
  return rows.filter(r => input.start <= r.data.date && r.data.date <= input.end);
}
range(globalThis.arguments)
