import type { ConfigContext, ExpoConfig } from 'expo/config';

// This app is installed alongside the ordinary app and uses a local development bundle.
export default ({ config }: ConfigContext): ExpoConfig => ({
  ...config,
  name: 'マネーちゃん Rust検証',
  slug: 'mane-rust-development',
  scheme: 'mane-rust-development',
  ios: { ...config.ios, bundleIdentifier: 'com.disnana.moneymanagement.rustdev' },
  android: { ...config.android, package: 'com.disnana.mane_chan.rustdev' },
  updates: { enabled: false },
  extra: { ...config.extra, maneRustDiagnostics: true },
});
