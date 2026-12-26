function add(record) {
  if (record.amount <= 0) throw Error('fixture-negative-amount');
  const id = evolia.storage.insert('records', record);
  return {created: !!id, id};
}
add(globalThis.arguments)
