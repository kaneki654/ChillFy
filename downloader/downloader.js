const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { DOWNLOADS, ALLOWED_EXTENSIONS } = require('./config');
const { safeName, addTrack } = require('./library');
const { readMetadata } = require('./metadata');
const { writeMp3Tags } = require('./tagger');
const { convertToMp3 } = require('./converter');

async function importAudio(tempPath, originalName, requestedFormat = 'original') {
  const ext = path.extname(originalName).toLowerCase();
  if (!ALLOWED_EXTENSIONS.has(ext)) throw new Error('Unsupported audio format.');
  const metadata = await readMetadata(tempPath);
  const title = metadata.title || path.basename(originalName, ext);
  const artist = metadata.artist || 'Unknown Artist';
  const outputExt = requestedFormat === 'mp3' ? '.mp3' : ext;
  const filename = `${safeName(artist)} - ${safeName(title)}-${crypto.randomBytes(3).toString('hex')}${outputExt}`;
  const outputPath = path.join(DOWNLOADS, filename);
  if (requestedFormat === 'mp3' && ext !== '.mp3') await convertToMp3(tempPath, outputPath);
  else await fs.copyFile(tempPath, outputPath);
  if (outputExt === '.mp3') {
    try { writeMp3Tags(outputPath, metadata); } catch (e) { await fs.rm(outputPath, { force: true }); throw e; }
  }
  const finalMeta = await readMetadata(outputPath);
  return addTrack({
    title, artist, album: metadata.album || '', duration: metadata.duration || finalMeta.duration || 0,
    isrc: metadata.isrc || null, format: outputExt.slice(1), filename,
    path: outputPath, size: (await fs.stat(outputPath)).size,
    source: 'user-import', status: 'downloaded', artwork: metadata.picture || null
  });
}
module.exports = { importAudio };
