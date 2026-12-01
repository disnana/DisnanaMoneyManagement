import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const [reference, directory] = process.argv.slice(2);
const { encodeAttachmentManifest, encodeAttachmentJson } =
  await import(pathToFileURL(resolve(reference)).href);
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jSvQAAAAASUVORK5CYII=',
  'base64',
);
const id = '支出 😸 / "\n';

function write(name, prefix, manifest) {
  const archive = Buffer.concat([prefix, manifest, png]);
  const complete = Buffer.concat([archive, createHash('sha256').update(archive).digest()]);
  writeFileSync(resolve(directory, name), complete);
  return complete;
}

const v2 = encodeAttachmentManifest([{ transactionIds: [id, 'second'], bytes: png.length, type: 'image/png' }]);
const primary = write('v2.dmmimages', v2.prefix, v2.manifest);
const legacy = Buffer.from(encodeAttachmentJson([{ transactionId: id, bytes: png.length, type: 'image/png' }]));
const prefix = Buffer.alloc(12);
prefix.write('DMMIMG1\n');
prefix.writeUInt32BE(legacy.length, 8);
write('v1.dmmimages', prefix, legacy);

const changed = Buffer.from(primary);
changed[changed.length - 33] ^= 0xff;
writeFileSync(resolve(directory, 'bad-digest.dmmimages'), changed);
writeFileSync(resolve(directory, 'truncated.dmmimages'), primary.subarray(0, -1));
writeFileSync(resolve(directory, 'trailing.dmmimages'), Buffer.concat([primary, Buffer.of(1)]));
writeFileSync(resolve(directory, 'id.txt'), id);
