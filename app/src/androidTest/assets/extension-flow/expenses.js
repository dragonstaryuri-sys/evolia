function expenses(input) {
  if (!input.month) throw Error('fixture-month-detail');
  const amounts = Object.create(null);
  let total = 0;
  for (let page = 1; ; page++) {
    const result = evolia.storage.list('records',page,100);
    for (const row of result.items) {
      if (row.type !== 'out' || !row.date.startsWith(input.month + '-')) continue;
      amounts[row.category] = (amounts[row.category] || 0) + row.amount;
      total += row.amount;
    }
    if (page * result.pageSize >= result.total || !result.items.length) break;
  }
  return {amounts, total};
}
expenses(globalThis.arguments)
