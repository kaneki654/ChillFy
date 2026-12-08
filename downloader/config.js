const path = require('node:path');
const ROOT = path.resolve(__dirname, '..');
// ChillFy.exe sets these when it runs its own copy of the server (launcher/ChillFy.cs);
// started from a source folder, everything stays beside the code as before.
const DATA = process.env.CHILLFY_DATA ? path.resolve(process.env.CHILLFY_DATA) : path.join(ROOT, 'database');
module.exports = {
  ROOT,
  PORT: Number(process.env.CHILLFY_PORT || 9798),
  HOST: process.env.CHILLFY_HOST || '127.0.0.1',
  DOWNLOADS: process.env.CHILLFY_DOWNLOADS ? path.resolve(process.env.CHILLFY_DOWNLOADS) : path.join(ROOT, 'Downloads'),
  DATA,
  DATABASE: path.join(DATA, 'downloads.json'),
  MAX_UPLOAD_BYTES: 1024 * 1024 * 1024,
  ALLOWED_EXTENSIONS: new Set(['.mp3', '.m4a', '.aac', '.flac', '.ogg', '.opus', '.wav', '.wma', '.mp4'])
};
