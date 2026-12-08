const { fetchTrack } = require('./fetcher');
const lib = require('./library');

const CONCURRENCY = 3;
const pending = [];            // { key, track, collections: Set<uri> }
const running = new Map();     // key -> job

const keyOf = t => t.uri || `${t.title}|${t.artist}`.toLowerCase();
const busy = uri => pending.some(j => j.collections.has(uri)) || [...running.values()].some(j => j.collections.has(uri));

function enqueue(track, collectionUri) {
  const key = keyOf(track);
  const job = running.get(key) || pending.find(j => j.key === key);
  if (job) job.collections.add(collectionUri);
  else pending.push({ key, track, collections: new Set([collectionUri]) });
}

function pump() {
  while (running.size < CONCURRENCY && pending.length) {
    const job = pending.shift();
    if (!job.collections.size) continue;
    running.set(job.key, job);
    run(job).finally(() => { running.delete(job.key); pump(); });
  }
}

async function run(job) {
  const t = job.track;
  try {
    let rec = (await lib.snapshot()).tracks.find(r => lib.matches(r, t));
    if (!rec) {
      rec = await fetchTrack({
        title: t.title, artist: t.artist, searchArtist: t.artists[0] || t.artist,
        album: t.album, albumArtist: t.albumArtist, trackNumber: t.trackNumber,
        artworkUrl: t.artwork, durationMs: t.durationMs, spotifyUri: t.uri, createdBy: 'collection'
      });
    }
    // the playlist may have been removed while this song was downloading
    if (job.collections.size) await lib.linkTracks([[rec.id, t.uri]], [...job.collections]);
    else if (rec.createdBy === 'collection' && !(rec.collections || []).length) await lib.removeTrack(rec.id);
  } catch (e) {
    console.warn(`[ChillFy queue] ${t.artist} - ${t.title}: ${e.message}`);
    for (const uri of job.collections) await lib.markFailed(uri, t.uri).catch(() => {});
  }
}

async function addCollection(col) {
  await lib.saveCollection(col);
  const { tracks } = await lib.snapshot();
  const have = [];
  for (const t of col.tracks) {
    const rec = tracks.find(r => lib.matches(r, t));
    if (rec) have.push([rec.id, t.uri]);
    else enqueue(t, col.uri);
  }
  if (have.length) await lib.linkTracks(have, [col.uri]);
  pump();
}

function cancel(uri) {
  for (const job of pending) job.collections.delete(uri);
  for (const job of running.values()) job.collections.delete(uri);
  for (let i = pending.length - 1; i >= 0; i--) if (!pending[i].collections.size) pending.splice(i, 1);
  return lib.removeCollection(uri);
}

async function summaries() {
  const db = await lib.snapshot();
  const have = new Set(db.tracks.flatMap(lib.uriList));
  const collections = db.collections.map(c => {
    const uris = (c.tracks || []).map(t => t.uri);
    const total = uris.length;
    const done = uris.filter(u => have.has(u)).length;
    const failed = (c.failed || []).filter(u => !have.has(u)).length;
    const status = busy(c.uri) || done + failed < total ? 'downloading' : (done ? 'downloaded' : 'failed');
    return { uri: c.uri, type: c.type, name: c.name, total, done, failed, status };
  });
  return { collections, trackUris: [...have] };
}

function stats() {
  return { pending: pending.filter(j => j.collections.size).length, running: running.size };
}

// After a restart, pick up whatever was still missing.
async function resume() {
  const db = await lib.snapshot();
  const have = new Set(db.tracks.flatMap(lib.uriList));
  for (const c of db.collections) {
    const failed = new Set(c.failed || []);
    for (const t of c.tracks || []) if (!have.has(t.uri) && !failed.has(t.uri)) enqueue(t, c.uri);
  }
  pump();
}

module.exports = { addCollection, cancel, summaries, resume, stats };
