import { createHash } from 'node:crypto';
import { mkdir, copyFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';

export const hashes = {
  'universal': 'cb5b37e1aaf6677021b00998a2510e54cee488a21acd85de19c8a25cae8625e0',
  'arm64-v8a': 'f13bb07de392afa0d20bf121bd4753fe92edec7533aed71835b12857a6eac466',
  'armeabi-v7a': '8aa0bccbd3997845343a4c6305663c8754b4e5ee8738099316ab6eaabae7d298'
};
export function verify(data, digest) {
  if (createHash('sha256').update(data).digest('hex') !== digest) throw Error('APK digest mismatch');
}
async function download(abi, digest) {
  const name = 'lecture-compressor-2.0.0-' + abi + '.apk';
  const url = 'https://github.com/shabanaleppo8547/Alshahoud_MP4/releases/download/v2.0.0/' + name;
  for (let attempt = 1; attempt <= 3; attempt++) {
    try {
      const response = await fetch(url, {signal: AbortSignal.timeout(90000)});
      if (!response.ok) throw Error(name + ' HTTP ' + response.status);
      const bytes = Buffer.from(await response.arrayBuffer());
      verify(bytes, digest);
      await writeFile('dist/apk/' + name, bytes);
      console.log('Verified', name, bytes.length);
      return;
    } catch (err) {
      if (attempt === 3) throw err;
      await new Promise(done => setTimeout(done, 1500 * attempt));
    }
  }
}
if (resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  await mkdir('dist/apk', {recursive:true});
  for (const [abi, digest] of Object.entries(hashes)) await download(abi, digest);
  await copyFile('site/index.html', 'dist/index.html');
}
