const mm = require('music-metadata');
const fs = require('node:fs/promises');
async function readMetadata(filePath) {
  try {
    const m = await mm.parseFile(filePath, { duration: true });
    const c = m.common || {};
    return {
      title: c.title || '', artist: c.artist || (c.artists || []).join(', '),
      album: c.album || '', albumArtist: c.albumartist || '',
      year: c.year || null, genre: c.genre || [], trackNumber: c.track?.no || null,
      duration: Math.round(m.format.duration || 0), format: m.format.container || '',
      bitrate: m.format.bitrate || null, isrc: c.isrc || null,
      pictureData: c.picture?.[0]?.data || null, pictureMime: c.picture?.[0]?.format || null,
      picture: c.picture?.[0] ? `data:${c.picture[0].format};base64,${c.picture[0].data.toString('base64')}` : null
    };
  } catch (error) {
    return { title: '', artist: '', album: '', duration: 0, format: '', metadataError: error.message };
  }
}
async function statFile(filePath) { const s = await fs.stat(filePath); return { size: s.size }; }
module.exports = { readMetadata, statFile };