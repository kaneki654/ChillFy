const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { DATABASE, DOWNLOADS } = require('./config');

async function ensureStorage() {
  await fs.mkdir(DOWNLOADS, { recursive: true });
  await fs.mkdir(path.dirname(DATABASE), { recursive: true });
  try { await fs.access(DATABASE); }
  catch { await fs.writeFile(DATABASE, JSON.stringify({ tracks: [], collections: [] }, null, 2)); }
}
async function readDb() {
  await ensureStorage();
  const data = JSON.parse(await fs.readFile(DATABASE, 'utf8'));
  return {
    tracks: Array.isArray(data && data.tracks) ? data.tracks : [],
    collections: Array.isArray(data && data.collections) ? data.collections : []
  };
}
async function writeDb(db) {
  const tmp = DATABASE + '.tmp';
  await fs.writeFile(tmp, JSON.stringify(db, null, 2));
  await fs.rename(tmp, DATABASE);
}

// Tracks of a playlist finish in parallel: every read and write of the file takes its turn.
let chain = Promise.resolve();
function serial(fn) {
  const run = chain.then(fn);
  chain = run.catch(() => {});
  return run;
}
const read = fn => serial(async () => fn(await readDb()));
const mutate = fn => serial(async () => {
  const db = await readDb();
  const out = await fn(db);
  await writeDb(db);
  return out;
});

function id() { return crypto.randomUUID(); }
// Keeps Japanese, accented and other non-ASCII letters; only replaces what Windows forbids in a file name
function safeName(value) {
  const cleaned = String(value || '')
    .normalize('NFC')
    .replace(/\s+/g, ' ')
    .replace(/[<>:"/\\|?*\u0000-\u001f\u007f]/g, '_')
    .trim();
  let out = '';   // at most 100 UTF-16 units (Windows allows 255 per file name), never splitting an emoji
  for (const ch of cleaned) { if (out.length + ch.length > 100) break; out += ch; }
  return out.replace(/[. ]+$/g, '') || 'Unknown';
}
const norm = s => String(s || '').normalize('NFKC').toLowerCase().replace(/\s+/g, ' ').trim();
function uriList(rec) {
  return [...new Set([rec.spotifyUri, ...(rec.spotifyUris || []), rec.spotifyId ? `spotify:track:${rec.spotifyId}` : null].filter(Boolean))];
}
// Same Spotify track, or same title by one of its artists (covers downloads made before URIs were stored).
function matches(rec, t) {
  if (t.uri && uriList(rec).includes(t.uri)) return true;
  if (!t.title || norm(rec.title) !== norm(t.title)) return false;
  const artist = norm(rec.artist);
  return !!artist && (artist === norm(t.artist) || (t.artists || []).some(a => norm(a) === artist));
}

const addTrack = track => mutate(db => {
  const record = { id: id(), addedAt: new Date().toISOString(), ...track };
  db.tracks.unshift(record);
  return record;
});
const listTracks = () => read(db => db.tracks);
const getTrack = trackId => read(db => db.tracks.find(t => t.id === trackId) || null);
const snapshot = () => read(db => db);

async function deleteFile(filename) {
  if (!filename) return;
  const target = path.resolve(DOWNLOADS, filename);
  if (target.startsWith(path.resolve(DOWNLOADS) + path.sep)) await fs.rm(target, { force: true });
}
async function removeTrack(trackId) {
  const track = await mutate(db => {
    const index = db.tracks.findIndex(t => t.id === trackId);
    return index < 0 ? null : db.tracks.splice(index, 1)[0];
  });
  if (!track) return false;
  await deleteFile(track.filename);
  return true;
}

// pairs: [[trackRecordId, spotifyTrackUri], ...] all joined to every collection in collectionUris
const linkTracks = (pairs, collectionUris) => mutate(db => {
  for (const [recordId, spotifyUri] of pairs) {
    const rec = db.tracks.find(t => t.id === recordId);
    if (!rec) continue;
    if (spotifyUri) {
      rec.spotifyUris = [...new Set([...(rec.spotifyUris || []), spotifyUri])];
      if (!rec.spotifyUri) rec.spotifyUri = spotifyUri;
    }
    rec.collections = [...new Set([...(rec.collections || []), ...collectionUris])];
  }
});

const saveCollection = col => mutate(db => {
  const now = new Date().toISOString();
  const index = db.collections.findIndex(c => c.uri === col.uri);
  const record = { addedAt: now, ...(index >= 0 ? db.collections[index] : {}), ...col, failed: [], updatedAt: now };
  if (index >= 0) db.collections[index] = record; else db.collections.unshift(record);
  return record;
});
const markFailed = (collectionUri, trackUri) => mutate(db => {
  const col = db.collections.find(c => c.uri === collectionUri);
  if (!col) return;
  col.failed = col.failed || [];
  if (!col.failed.includes(trackUri)) col.failed.push(trackUri);
});

// Drops the collection and deletes the files only it was holding. Songs downloaded on their own stay.
async function removeCollection(uri) {
  const orphans = await mutate(db => {
    const index = db.collections.findIndex(c => c.uri === uri);
    if (index < 0) return null;
    db.collections.splice(index, 1);
    const gone = [];
    db.tracks = db.tracks.filter(rec => {
      if (!(rec.collections || []).includes(uri)) return true;
      rec.collections = rec.collections.filter(c => c !== uri);
      if (rec.collections.length || rec.createdBy !== 'collection') return true;
      gone.push(rec);
      return false;
    });
    return gone;
  });
  if (!orphans) return false;
  for (const rec of orphans) await deleteFile(rec.filename).catch(() => {});
  return true;
}

module.exports = {
  ensureStorage, safeName, matches, uriList, snapshot,
  addTrack, listTracks, getTrack, removeTrack,
  linkTracks, saveCollection, markFailed, removeCollection
};
