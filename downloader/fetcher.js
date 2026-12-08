const { spawn, spawnSync } = require('node:child_process');
const path = require('node:path');
const fs = require('node:fs/promises');
const crypto = require('node:crypto');
const https = require('node:https');
const http = require('node:http');
const { DOWNLOADS } = require('./config');
const { safeName, addTrack } = require('./library');
const { writeMp3Tags } = require('./tagger');

// Resolve yt-dlp on first use: the command, the Python ChillFy.exe found (CHILLFY_PYTHON), then python/py.
// It used to be looked up at startup and threw, so a missing yt-dlp took the whole server down.
// (On many PCs plain `python` is the Microsoft Store stub, which runs nothing.)
let ytdlpFound = null;
function resolveYtDlp() {
  if (ytdlpFound) return ytdlpFound;
  const tries = [];
  if (process.env.CHILLFY_YTDLP) tries.push({ cmd: process.env.CHILLFY_YTDLP, args: [] });
  tries.push({ cmd: 'yt-dlp', args: [] });
  if (process.env.CHILLFY_PYTHON) tries.push({ cmd: process.env.CHILLFY_PYTHON, args: ['-m', 'yt_dlp'] });
  tries.push({ cmd: 'python', args: ['-m', 'yt_dlp'] }, { cmd: 'py', args: ['-3', '-m', 'yt_dlp'] });
  for (const t of tries) {
    const r = spawnSync(t.cmd, [...t.args, '--version'], { encoding: 'utf8', windowsHide: true });
    if (r.status === 0) return (ytdlpFound = t);
  }
  throw new Error('yt-dlp not found. Run: pip install yt-dlp');
}

// Resolve ffmpeg: check PATH, then known locations
function resolveFfmpeg() {
  const r = spawnSync('ffmpeg', ['-version'], { encoding: 'utf8', windowsHide: true });
  if (r.status === 0) return null; // null = use PATH, no --ffmpeg-location needed
  const candidates = [
    path.join(process.env.LOCALAPPDATA || '', 'CapCut', 'Apps'),
    path.join(process.env.ProgramFiles || '', 'ffmpeg', 'bin'),
    path.join(process.env['ProgramFiles(x86)'] || '', 'ffmpeg', 'bin'),
    'C:\\ffmpeg\\bin'
  ];
  const { readdirSync, statSync } = require('node:fs');
  for (const base of candidates) {
    try {
      // CapCut stores versioned subdirs like Apps\9.6.0.xxx\ffmpeg.exe
      const entries = readdirSync(base);
      for (const e of entries) {
        const candidate = path.join(base, e, 'ffmpeg.exe');
        try { statSync(candidate); return path.dirname(candidate); } catch {}
      }
    } catch {}
    const direct = path.join(base, 'ffmpeg.exe');
    try { statSync(direct); return path.dirname(direct); } catch {}
  }
  return null; // will error when yt-dlp tries to convert
}

const ffmpegDir = resolveFfmpeg();

function fetchBuffer(url) {
  return new Promise((resolve, reject) => {
    const mod = url.startsWith('https') ? https : http;
    const req = mod.get(url, { timeout: 12000 }, (res) => {
      if (res.statusCode !== 200) return reject(new Error(`HTTP ${res.statusCode}`));
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => resolve(Buffer.concat(chunks)));
      res.on('error', reject);
    });
    req.on('error', reject);
    req.on('timeout', () => { req.destroy(); reject(new Error('timeout')); });
  });
}

// Download audio as m4a (CapCut's ffmpeg has an AAC encoder but no libmp3lame); resolves to the file or null.
function download(tmpDir, tmpId, target, extra) {
  let ytdlp;
  try { ytdlp = resolveYtDlp(); } catch (e) { return Promise.reject(e); }
  const args = [
    ...ytdlp.args,
    target,
    '-x', '--audio-format', 'm4a',
    '--no-playlist', '--no-part', '--quiet', '--no-warnings',
    '-o', path.join(tmpDir, `${tmpId}.%(ext)s`),
    '--print', 'after_move:filepath',
    ...extra,
    ...(ffmpegDir ? ['--ffmpeg-location', ffmpegDir] : [])
  ];
  return new Promise((resolve, reject) => {
    const child = spawn(ytdlp.cmd, args, { windowsHide: true });
    let out = '', err = '';
    child.stdout.on('data', d => { out += d; });
    child.stderr.on('data', d => { err += d; });
    child.on('error', e => reject(new Error(`Failed to start yt-dlp: ${e.message}`)));
    child.on('close', async (code) => {
      // 101: stopped by --max-downloads after the first matching result
      if (code !== 0 && code !== 101) return reject(new Error(`yt-dlp exited ${code}: ${err.slice(-600)}`));
      const printed = (out.trim().split(/\r?\n/).filter(Boolean).pop() || '').trim();
      if (printed && await fs.access(printed).then(() => true, () => false)) return resolve(printed);
      const files = await fs.readdir(tmpDir).catch(() => []);
      const match = files.find(f => f.startsWith(tmpId));
      resolve(match ? path.join(tmpDir, match) : null);
    });
  });
}

async function fetchTrack({ title, artist, searchArtist, album, albumArtist, trackNumber, artworkUrl, durationMs, duration, isrc, spotifyId, spotifyUri, createdBy }) {
  if (!title) throw new Error('title is required');

  const tmpId = crypto.randomBytes(6).toString('hex');
  const tmpDir = path.join(__dirname, '.incoming');
  await fs.mkdir(tmpDir, { recursive: true });

  const who = searchArtist || artist;
  const query = who ? `${who} - ${title}` : title;

  // Prefer the first of the top results whose length matches the Spotify track (skips long music-video cuts)
  let dlPath = null;
  const secs = Math.round((durationMs || duration || 0) / 1000);
  if (secs > 0) {
    const lo = Math.max(0, secs - Math.max(15, Math.round(secs * 0.1)));
    const hi = secs + Math.max(30, Math.round(secs * 0.15));
    dlPath = await download(tmpDir, tmpId, `ytsearch5:${query}`,
      ['--match-filter', `duration >= ${lo} & duration <= ${hi}`, '--max-downloads', '1']);
  }
  if (!dlPath) dlPath = await download(tmpDir, tmpId, `ytsearch1:${query}`, []);
  if (!dlPath) throw new Error('yt-dlp produced no output file');

  // Convert m4a → mp3 using mp3_mf (Windows MediaFoundation, available on all Win10+)
  const mp3Path = dlPath.replace(/\.\w+$/, '.mp3');
  const ffmpegExe = ffmpegDir
    ? path.join(ffmpegDir, 'ffmpeg.exe')
    : 'ffmpeg';
  await new Promise((resolve, reject) => {
    const child = spawn(ffmpegExe, [
      '-nostdin', '-y', '-i', dlPath,
      '-vn', '-c:a', 'mp3_mf', '-q:a', '2', mp3Path
    ], { windowsHide: true });
    let stderr = '';
    child.stderr.on('data', d => { stderr += d; });
    child.on('error', e => reject(new Error(`ffmpeg not found: ${e.message}`)));
    child.on('close', code => {
      if (code === 0) return resolve();
      // mp3_mf failed — keep the m4a instead (non-fatal)
      console.warn('[ChillFy fetcher] mp3_mf conversion failed, keeping m4a:', stderr.slice(-400));
      resolve();
    });
  });
  const actualDlPath = await fs.access(mp3Path).then(() => mp3Path).catch(() => dlPath);
  const ext = path.extname(actualDlPath);

  const filename = `${safeName(artist || 'Unknown')} - ${safeName(title)}-${tmpId}${ext}`;
  const destPath = path.join(DOWNLOADS, filename);
  await fs.mkdir(DOWNLOADS, { recursive: true });

  try { await fs.rename(actualDlPath, destPath); }
  catch { await fs.copyFile(actualDlPath, destPath); await fs.rm(actualDlPath, { force: true }); }
  // Clean up intermediate m4a if we converted
  if (actualDlPath !== dlPath) await fs.rm(dlPath, { force: true }).catch(() => {});

  let pictureData = null;
  if (artworkUrl) {
    try { pictureData = await fetchBuffer(artworkUrl); } catch {}
  }

  if (ext === '.mp3') {
    try {
      writeMp3Tags(destPath, {
        title, artist: artist || '', album: album || '', albumArtist: albumArtist || '', trackNumber: trackNumber || undefined,
        pictureData: pictureData || undefined, pictureMime: 'image/jpeg'
      });
    } catch (e) {
      console.warn('[ChillFy fetcher] ID3 tagging failed:', e.message);
    }
  }

  const stat = await fs.stat(destPath);
  const trackId = spotifyId || ((spotifyUri || '').match(/^spotify:track:(\w+)$/) || [])[1] || null;
  return addTrack({
    title, artist: artist || '', album: album || '',
    duration: durationMs || duration || 0, isrc: isrc || null, spotifyId: trackId,
    spotifyUri: spotifyUri || null, spotifyUris: spotifyUri ? [spotifyUri] : [], collections: [],
    createdBy: createdBy || 'single',
    format: ext.slice(1), filename, path: destPath, size: stat.size,
    source: 'yt-dlp', status: 'downloaded', artwork: artworkUrl || null
  });
}

module.exports = { fetchTrack };
