const path = require('node:path');
const { getDefaultConfig } = require('expo/metro-config');

const repository = process.env.MANE_PREVIEW_REPOSITORY;
if (!repository) throw new Error('Launch the preview with tools/expo-preview/start.mjs.');

const appSource = path.join(repository, 'apps/mobile/src');
const coreSource = path.join(repository, 'packages/core/src');
const config = getDefaultConfig(__dirname);
config.watchFolders = [path.join(repository, 'apps/mobile'), coreSource];

const fixtureModules = {
  'expo-router': 'router.tsx',
  '@/lib/androidAccount': 'account.ts',
  '@/lib/receiptDraftFiles': 'receiptFiles.ts',
  '@/lib/receiptDiagnostics': 'diagnostics.ts',
};
config.resolver.resolveRequest = (context, name, platform) => {
  if (name === './preferences' && path.dirname(context.originModulePath) === path.join(appSource, 'lib')) {
    return context.resolveRequest(context, path.join(__dirname, 'preferences.ts'), platform);
  }
  if (Object.hasOwn(fixtureModules, name)) {
    return context.resolveRequest(context, path.join(__dirname, fixtureModules[name]), platform);
  }
  if (name.startsWith('@/')) {
    return context.resolveRequest(context, path.join(appSource, name.slice(2)), platform);
  }
  if (name.startsWith('@dmm/core/')) {
    return context.resolveRequest(context, path.join(coreSource, name.slice('@dmm/core/'.length)), platform);
  }
  return context.resolveRequest(context, name, platform);
};

module.exports = config;
