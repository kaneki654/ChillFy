const express = require('express');
const multer = require('multer');
const fs = require('node:fs/promises');
const path = require('node:path');
const { HOST, PORT, DOWNLOADS, DATA, MAX_UPLOAD_BYTES, ALLOWED_EXTENSIONS } = require('./config');
const { ensureStorage, listTracks, getTrack, removeTrack } = require('./library');
const { importAudio } = require('./downloader');
const { fetchTrack } = require('./fetcher');
const queue = require('./queue');
const { readMetadata } = require('./metadata');
const app = express();
const upload = multer({ dest: path.join(__dirname, '.incoming'), limits: { fileSize: MAX_UPLOAD_BYTES } });
app.disable('x-powered-by');
app.use(express.json({ limit: '20mb' }));
app.use((req, res, next) => {
  const origin = req.headers.origin || '';
  if (/^https?:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/i.test(origin) || /^https:\/\/xpui\.app\.spotify\.com$/i.test(origin)) res.setHeader('Access-Control-Allow-Origin', origin);
  res.setHeader('Vary', 'Origin');
  res.setHeader('Access-Control-Allow-Methods', 'GET,POST,DELETE,OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
  if (req.method === 'OPTIONS') return res.sendStatus(204);
  next();
});
app.get('/api/health', (_req, res) => res.json({ ok: true, service: 'ChillFy Downloads', version: 1 }));
app.post('/api/debug', async (req, res) => {
  try { await fs.writeFile(path.join(DATA, 'ui_debug.json'), JSON.stringify(req.body, null, 2)); } catch {}
  res.json({ ok: true });
});
app.get('/api/downloads', async (_req, res, next) => { try { res.json({ tracks: await listTracks() }); } catch (e) { next(e); } });
app.get('/api/downloads/check', async (req, res, next) => {
  try {
    const title = (req.query.title || '').toLowerCase();
    const artist = (req.query.artist || '').toLowerCase();
    const tracks = await listTracks();
    const found = tracks.find(t =>
      (t.title || '').toLowerCase() === title &&
      (t.artist || '').toLowerCase() === artist
    );
    res.json({ downloaded: !!found, track: found || null });
  } catch (e) { next(e); }
});
app.post('/api/downloads/fetch', async (req, res, next) => {
  const { title, artist } = req.body || {};
  if (!title) return res.status(400).json({ error: 'title is required' });
  try {
    const track = await fetchTrack(req.body);
    res.status(201).json({ track });
  } catch (e) { next(e); }
});
// Whole playlists / albums / Liked Songs, sent by Spotify's own Download button (theme/lofi.js)
const str = (v, max = 300) => (typeof v === 'string' ? v : '').slice(0, max);
function cleanTrack(t) {
  if (!t || !str(t.title)) return null;
  const artists = Array.isArray(t.artists) ? t.artists.map(a => str(a)).filter(Boolean) : [];
  return {
    uri: /^spotify:track:[A-Za-z0-9]+$/.test(t.uri || '') ? t.uri : '',
    title: str(t.title), artist: str(t.artist) || artists.join(', '), artists,
    album: str(t.album), albumArtist: str(t.albumArtist),
    trackNumber: Number(t.trackNumber) || null, discNumber: Number(t.discNumber) || null,
    durationMs: Number(t.durationMs) || 0,
    artwork: /^https:\/\/i\.scdn\.co\/image\/[A-Za-z0-9]+$/.test(t.artwork || '') ? t.artwork : null
  };
}
// songs still queued or downloading; ChillFy.exe waits for 0 before it stops the server
app.get('/api/queue', (_req, res) => res.json(queue.stats()));
app.get('/api/collections', async (_req, res, next) => {
  try { res.json(await queue.summaries()); } catch (e) { next(e); }
});
app.post('/api/collections', async (req, res, next) => {
  const body = req.body || {};
  const uri = str(body.uri, 200);
  if (!/^spotify:[A-Za-z0-9:_-]+$/.test(uri)) return res.status(400).json({ error: 'a Spotify uri is required' });
  const tracks = (Array.isArray(body.tracks) ? body.tracks : []).map(cleanTrack).filter(Boolean);
  if (!tracks.length) return res.status(400).json({ error: 'there are no songs to download' });
  try {
    await queue.addCollection({ uri, type: str(body.type, 20) || 'playlist', name: str(body.name) || 'Playlist', tracks });
    const { collections } = await queue.summaries();
    res.status(202).json({ collection: collections.find(c => c.uri === uri) || null });
  } catch (e) { next(e); }
});
app.delete('/api/collections/:uri', async (req, res, next) => {
  try { res.json({ ok: await queue.cancel(req.params.uri) }); } catch (e) { next(e); }
});
app.post('/api/metadata', upload.single('audio'), async (req, res, next) => {
  if (!req.file) return res.status(400).json({ error: 'Select an audio file.' });
  try { res.json({ metadata: await readMetadata(req.file.path) }); }
  catch (e) { next(e); }
  finally { await fs.rm(req.file.path, { force: true }).catch(() => {}); }
});
app.post('/api/downloads/import', upload.single('audio'), async (req, res, next) => {
  if (!req.file) return res.status(400).json({ error: 'Select an audio file.' });
  const ext = path.extname(req.file.originalname).toLowerCase();
  if (!ALLOWED_EXTENSIONS.has(ext)) { await fs.rm(req.file.path, { force: true }); return res.status(415).json({ error: 'Unsupported audio format.' }); }
  try {
    const track = await importAudio(req.file.path, req.file.originalname, req.body.format || 'original');
    res.status(201).json({ track });
  } catch (e) { next(e); }
  finally { await fs.rm(req.file.path, { force: true }).catch(() => {}); }
});
app.get('/api/downloads/:id/file', async (req, res, next) => {
  try {
    const track = await getTrack(req.params.id);
    if (!track) return res.status(404).json({ error: 'Track not found.' });
    res.download(path.join(DOWNLOADS, track.filename), track.filename);
  } catch (e) { next(e); }
});
app.delete('/api/downloads/:id', async (req, res, next) => {
  try { const ok = await removeTrack(req.params.id); res.status(ok ? 200 : 404).json({ ok }); }
  catch (e) { next(e); }
});
app.use((err, _req, res, _next) => {
  console.error('[ChillFy Downloads]', err);
  const status = err instanceof multer.MulterError ? 400 : 500;
  res.status(status).json({ error: err.message || 'Internal server error.' });
});
(async () => {
  await ensureStorage();
  await fs.mkdir(path.join(__dirname, '.incoming'), { recursive: true });
  app.listen(PORT, HOST, () => console.log(`ChillFy Downloads running at http://${HOST}:${PORT}`));
  queue.resume().catch(e => console.error('[ChillFy Downloads] resume failed:', e.message));
})();
