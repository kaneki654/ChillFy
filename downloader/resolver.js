const fs = require('node:fs/promises');
const path = require('node:path');
const { DOWNLOADS } = require('./config');
const { readMetadata } = require('./metadata');
const { scoreMatch } = require('./matcher');
async function searchLocal(reference) {
    let files = [];
    try { files = await fs.readdir(DOWNLOADS); } catch {}
    const matches = [];
    for (const filename of files) {
        const full = path.join(DOWNLOADS, filename);
        try {
            const meta = await readMetadata(full);
            const score = scoreMatch(reference, meta);
            if (score > 0) matches.push({ filename, metadata: meta, score });
        } catch {}
    }
    return matches.sort((a, b) => b.score - a.score);
}
async function resolve(reference) {
    const results = await searchLocal(reference);
    return results[0] || null;
}
module.exports = { searchLocal, resolve }; 