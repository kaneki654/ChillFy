function normalize(s) { return String(s || '').normalize('NFKD').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim(); }
function scoreMatch(reference, candidate) {
  const a = normalize(reference.title), b = normalize(candidate.title);
  const aa = normalize(reference.artist), ba = normalize(candidate.artist);
  if (!a || !b) return 0;
  let score = a === b ? 0.75 : (a.includes(b) || b.includes(a) ? 0.45 : 0);
  if (aa && ba) score += aa === ba ? 0.25 : (aa.includes(ba) || ba.includes(aa) ? 0.12 : 0);
  if (reference.duration && candidate.duration) {
    const delta = Math.abs(reference.duration - candidate.duration);
    score += delta <= 2 ? 0.08 : delta <= 5 ? 0.04 : 0;
  }
  if (reference.isrc && candidate.isrc && reference.isrc === candidate.isrc) score = 1;
  return Math.min(1, score);
}
module.exports = { normalize, scoreMatch };
