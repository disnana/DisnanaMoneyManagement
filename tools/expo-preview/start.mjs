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
const args = process.argv.slice(2);
const publish = args.length === 1 && args[0] === '--publish-android';
const projectId = process.env.EXPO_PROJECT_ID?.trim();
if (publish && !/^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i.test(projectId ?? '')) {
  throw new Error('Set EXPO_PROJECT_ID to the Expo project UUID before publishing.');
}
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
  const app = publish ? JSON.parse(await readFile(join(mobile, 'app.json'), 'utf8')).expo : null;
  await writeFile(join(workspace, 'app.json'), JSON.stringify({ expo: {
    name: 'マネーちゃん UIプレビュー', slug: app?.slug ?? 'mane-ui-preview',
    version: '1.0.0', userInterfaceStyle: 'automatic',
    ...(publish && {
      owner: app.owner,
      runtimeVersion: { policy: 'sdkVersion' },
      updates: { url: `https://u.expo.dev/${projectId}` },
      extra: { eas: { projectId } },
    }),
  } }));
  const command = publish ? 'bunx' : process.execPath;
  const commandArgs = publish ? [
    'eas-cli@27.10.0', 'update', '--channel', 'ui-preview', '--platform', 'android',
    '--environment', 'preview', '--message', `Android UI preview ${process.env.GITHUB_SHA?.slice(0, 12) ?? ''}`.trim(),
    '--emit-metadata', '--non-interactive',
  ] : [cli, 'start', '--go', ...args];
  const child = spawn(command, commandArgs, {
    cwd: workspace, stdio: publish ? ['inherit', 2, 'inherit'] : 'inherit', env: {
      ...process.env,
      ...(publish && { EAS_NO_VCS: '1', EAS_BUILD_NO_EXPO_GO_WARNING: 'true' }),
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
    if (publish && code === 0) {
      const metadata = JSON.parse(await readFile(join(workspace, 'dist', 'eas-update-metadata.json'), 'utf8'));
      process.stdout.write(`${JSON.stringify(metadata.updates)}\n`);
    }
    process.exitCode = code ?? (publish ? 1 : 0);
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
