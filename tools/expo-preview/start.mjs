import { spawn } from 'node:child_process';
import { chmod, cp, mkdtemp, readdir, readFile, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const source = dirname(fileURLToPath(import.meta.url));
const repository = resolve(source, '../..');
const mobile = join(repository, 'apps/mobile');
const dependencies = join(mobile, 'node_modules');
const cli = join(dependencies, 'expo/bin/cli');
try {
  await readFile(cli);
} catch {
  console.error('Install the mobile dependencies first: cd apps/mobile && bun install --frozen-lockfile');
  process.exit(1);
}

async function makeCacheWritable(directory) {
  await chmod(directory, 0o700);
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    if (entry.isDirectory()) await makeCacheWritable(join(directory, entry.name));
  }
}

const workspace = await mkdtemp(join(tmpdir(), 'mane-expo-preview-'));
try {
  const packageInfo = JSON.parse(await readFile(join(mobile, 'package.json'), 'utf8'));
  for (const file of ['metro.config.js', 'index.tsx', 'account.ts', 'router.tsx', 'diagnostics.ts', 'receiptFiles.ts', 'preferences.ts']) {
    await cp(join(source, file), join(workspace, file));
  }
  await symlink(dependencies, join(workspace, 'node_modules'), 'junction');
  await writeFile(join(workspace, 'package.json'), JSON.stringify({
    name: 'mane-expo-preview', version: '1.0.0', private: true, main: 'index.tsx',
    dependencies: packageInfo.dependencies,
  }));
  await writeFile(join(workspace, 'app.json'), JSON.stringify({ expo: {
    name: 'マネーちゃん UIプレビュー', slug: 'mane-ui-preview',
    version: '1.0.0', userInterfaceStyle: 'automatic',
  } }));
  const child = spawn(process.execPath, [cli, 'start', '--go', ...process.argv.slice(2)], {
    cwd: workspace, stdio: 'inherit', env: {
      ...process.env,
      MANE_PREVIEW_REPOSITORY: repository,
      EXPO_NO_DOTENV: '1',
      EXPO_NO_TELEMETRY: '1',
      __UNSAFE_EXPO_HOME_DIRECTORY: join(workspace, '.expo-home'),
      XDG_CACHE_HOME: join(workspace, 'cache'),
      TMPDIR: workspace,
    },
  });
  const interrupt = () => child.kill('SIGINT');
  const terminate = () => child.kill('SIGTERM');
  process.once('SIGINT', interrupt);
  process.once('SIGTERM', terminate);
  try {
    const code = await new Promise((done, reject) => {
      child.once('error', reject);
      child.once('exit', done);
    });
    process.exitCode = code ?? 0;
  } finally {
    process.off('SIGINT', interrupt);
    process.off('SIGTERM', terminate);
  }
} finally {
  try {
    await rm(workspace, { recursive: true, force: true });
  } catch (error) {
    if (error.code !== 'EACCES' && error.code !== 'EPERM') throw error;
    await makeCacheWritable(workspace);
    await rm(workspace, { recursive: true, force: true });
  }
}
