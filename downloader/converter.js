const { spawn } = require('node:child_process');
const path = require('node:path');
const fs = require('node:fs/promises');
async function convertToMp3(input, output) {
  await fs.mkdir(path.dirname(output), { recursive: true });
  return new Promise((resolve, reject) => {
    const child = spawn('ffmpeg', ['-nostdin', '-y', '-i', input, '-vn', '-codec:a', 'libmp3lame', '-q:a', '2', output], { windowsHide: true });
    let stderr = '';
    child.stderr.on('data', d => { stderr += d.toString(); });
    child.on('error', e => reject(new Error(`Could not start ffmpeg. Install FFmpeg and add it to PATH. ${e.message}`)));
    child.on('close', code => code === 0 ? resolve(output) : reject(new Error(`FFmpeg failed (${code}): ${stderr.slice(-1200)}`)));
  });
}
module.exports = { convertToMp3 };
