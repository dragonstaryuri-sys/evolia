function time(s) {
  const ms = Date.parse(s + 'T00:00:00Z');
  if (!isFinite(ms) || new Date(ms).toISOString().slice(0,10) !== s) throw Error('fixture-date-detail');
  return ms;
}
function difference(input) {
  const days = Math.abs(time(input.start) - time(input.end)) / 86400000;
  return {days, weeks: Math.round(days / 7 * 100) / 100};
}
difference(globalThis.arguments)
