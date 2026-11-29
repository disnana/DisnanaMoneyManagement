const settings = new Map<string, string>();

export function readPreference(key: string) {
  return settings.get(key) ?? null;
}

export function savePreference(key: string, value: string) {
  settings.set(key, value);
  return true;
}
