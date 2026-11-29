import { useSyncExternalStore } from 'react';
import { Appearance } from 'react-native';
import { readPreference, savePreference } from './preferences';

/** "system" (default) follows the OS live; "light"/"dark" are explicit user choices. */
export type ThemePref = 'system' | 'light' | 'dark';

const KEY = 'dmm_theme';
const listeners = new Set<() => void>();
const storedMode = readPreference(KEY);
let mode: ThemePref = storedMode === 'light' || storedMode === 'dark' ? storedMode : 'system';
let appearanceSubscription: ReturnType<typeof Appearance.addChangeListener> | undefined;

function notify() {
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  const first = listeners.size === 0;
  listeners.add(listener);
  if (first) {
    appearanceSubscription = Appearance.addChangeListener(() => {
      if (mode === 'system') notify();
    });
  }
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) {
      appearanceSubscription?.remove();
      appearanceSubscription = undefined;
    }
  };
}

export function getThemePref(): ThemePref {
  return mode;
}

/** 'auto' removes the app-level override so the OS decides again (RN 0.88 Appearance API). */
export function applyThemePref(pref: ThemePref = getThemePref()): void {
  // react-native-web (the browser preview) has no override API; native iOS/Android do
  if (typeof Appearance.setColorScheme === 'function') {
    Appearance.setColorScheme(pref === 'system' ? 'auto' : pref);
  }
}

export function setThemePref(pref: ThemePref): void {
  if (pref === mode) {
    applyThemePref(pref);
    return;
  }
  if (!savePreference(KEY, pref)) return;
  mode = pref;
  applyThemePref(pref);
  notify();
}

export function useThemePref(): [ThemePref, (p: ThemePref) => void] {
  const pref = useSyncExternalStore(subscribe, getThemePref, getThemePref);
  return [pref, setThemePref];
}

function getThemeColorScheme(): 'light' | 'dark' {
  if (mode !== 'system') return mode;
  return Appearance.getColorScheme() === 'dark' ? 'dark' : 'light';
}

export function useThemeColorScheme(): 'light' | 'dark' {
  return useSyncExternalStore(subscribe, getThemeColorScheme, getThemeColorScheme);
}

// Apply the saved choice before the first render so there is no flash of the wrong theme
applyThemePref();
