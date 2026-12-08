const NodeID3 = require('node-id3');
function writeMp3Tags(filePath, metadata) {
  const tags = {
    title: metadata.title || undefined, artist: metadata.artist || undefined,
    album: metadata.album || undefined, performerInfo: metadata.albumArtist || undefined,
    year: metadata.year ? String(metadata.year) : undefined,
    genre: Array.isArray(metadata.genre) ? metadata.genre.join('/') : metadata.genre || undefined,
    trackNumber: metadata.trackNumber ? String(metadata.trackNumber) : undefined,
    image: metadata.pictureData ? { mime: metadata.pictureMime || 'image/jpeg', type: { id: 3, name: 'front cover' }, description: 'Album cover', imageBuffer: metadata.pictureData } : undefined
  };
  const result = NodeID3.write(tags, filePath);
  if (!result) throw new Error('ID3 metadata write failed');
  return true;
}
module.exports = { writeMp3Tags };
