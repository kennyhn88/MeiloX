import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.dirname(fileURLToPath(import.meta.url));
const [manifest, script, notice] = await Promise.all([
  readFile(path.join(root, 'manifest.json'), 'utf8').then(JSON.parse),
  readFile(path.join(root, 'index.js'), 'utf8'),
  readFile(path.join(root, 'NOTICE'), 'utf8'),
]);
const digest = createHash('sha256').update(script).digest('hex');
assert.equal(digest, '58e8cb1403a0eb394d6405dc560c3cd4329fa62aa19c5d753d048a9a6e626d97');
assert.equal(manifest.id, `compat.lx.${digest.slice(0, 40)}`);
assert.equal(manifest.providerId, manifest.id);
assert.equal(manifest.compatibility, 'lx');
assert.deepEqual(manifest.capabilities, ['playback.resolve']);
assert.deepEqual(new Set(manifest.compatibilityPlatforms), new Set(['wy', 'tx', 'kw', 'kg', 'mg']));
assert.match(script, /裤佬SVIP音源/);
assert.match(script, /globalThis\.lx/);
assert.match(notice, /裤佬 \| 安妮 \| 星海/);
assert.match(notice, /does not provide a separate license/i);
for (const host of [
  'api.music.lerd.dpdns.org', 'api.vkeys.cn', 'nmobi.kuwo.cn', 'c.wwwweb.top',
  'yy.zddyr.top', 'zrcdy.dpdns.org', 'music-api.gdstudio.xyz', 'api.chksz.com',
  'api.qs.vip', 'api.qs.la', 'jsnzkpg.github.io',
]) assert.ok(manifest.permissions.network.includes(host), `missing grant for ${host}`);
assert.ok(manifest.permissions.network.includes('*.music.126.net'));
console.log('Kulao LX source package metadata and pinned script are consistent.');
