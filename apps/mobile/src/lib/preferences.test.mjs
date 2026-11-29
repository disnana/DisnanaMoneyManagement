import { beforeEach, describe, expect, it, vi } from 'vitest';

const device = vi.hoisted(() => ({
  getItem: vi.fn(),
  setItem: vi.fn(),
  alert: vi.fn(),
  setColorScheme: vi.fn(),
  getColorScheme: vi.fn(),
  addChangeListener: vi.fn(),
  removeAppearanceListener: vi.fn(),
  useSyncExternalStore: vi.fn((_, snapshot) => snapshot()),
  vibrate: vi.fn(() => Promise.resolve()),
  authenticate: vi.fn(async () => ({ success: true })),
}));
vi.mock('./kv', () => ({ kv: device }));
vi.mock('react', () => ({
  useSyncExternalStore: device.useSyncExternalStore,
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'android', Version: 31 },
  Alert: { alert: device.alert },
  Appearance: {
    setColorScheme: device.setColorScheme,
    getColorScheme: device.getColorScheme,
    addChangeListener: device.addChangeListener,
  },
}));
vi.mock('react-native-reanimated', () => ({ useReducedMotion: () => false }));
vi.mock('expo-haptics', () => ({
  AndroidHaptics: { Clock_Tick: 1 },
  performAndroidHapticsAsync: device.vibrate,
  notificationAsync: device.vibrate,
  NotificationFeedbackType: { Success: 1 },
}));
vi.mock('expo-local-authentication', () => ({
  authenticateAsync: device.authenticate,
  hasHardwareAsync: async () => true,
  isEnrolledAsync: async () => true,
}));

async function preferences() {
  const [lock, home, haptics, motion, theme] = await Promise.all([
    import('./appLock'), import('./homeAssetVisibility'), import('./haptics'), import('./motionPref'), import('./themePref'),
  ]);
  return { lock, home, haptics, motion, theme };
}

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  device.getItem.mockReset().mockReturnValue(null);
  device.setItem.mockReset();
  device.getColorScheme.mockReset().mockReturnValue('light');
  device.addChangeListener.mockReturnValue({ remove: device.removeAppearanceListener });
  device.authenticate.mockReset().mockResolvedValue({ success: true });
});

describe('mobile appearance', () => {
  it.each([
    ['dark', 'light', '#0E1413', '#000000'],
    ['light', 'dark', '#F3F7F6', '#F2F2F7'],
  ])('keeps the selected %s palette when native reports %s', async (pref, nativeScheme, android, ios) => {
    const theme = await import('./themePref');
    const androidPalette = await import('./theme');
    const iosPalette = await import('./theme.ios');
    theme.useThemeColorScheme();
    const [subscribe] = device.useSyncExternalStore.mock.lastCall;
    const changed = vi.fn();
    const unsubscribe = subscribe(changed);
    try {
      theme.setThemePref(pref);
      device.getColorScheme.mockReturnValue(nativeScheme);
      device.addChangeListener.mock.lastCall[0]({ colorScheme: nativeScheme });

      expect(theme.useThemePref()[0]).toBe(pref);
      expect(androidPalette.usePalette().bg).toBe(android);
      expect(iosPalette.usePalette().bg).toBe(ios);
      expect(changed).toHaveBeenCalledTimes(1);
      expect(device.getItem).toHaveBeenCalledTimes(1);
      expect(device.setItem).toHaveBeenCalledExactlyOnceWith('dmm_theme', pref);
    } finally {
      unsubscribe();
    }
  });

  it('uses one appearance subscription and follows the device in automatic mode', async () => {
    device.getItem.mockReturnValue('dark');
    const theme = await import('./themePref');
    expect(theme.useThemeColorScheme()).toBe('dark');
    const [subscribe] = device.useSyncExternalStore.mock.lastCall;
    const first = vi.fn();
    const second = vi.fn();
    const unsubscribeFirst = subscribe(first);
    const unsubscribeSecond = subscribe(second);

    expect(device.addChangeListener).toHaveBeenCalledTimes(1);
    theme.setThemePref('system');
    expect(device.setColorScheme).toHaveBeenLastCalledWith('auto');
    expect(theme.useThemeColorScheme()).toBe('light');
    device.getColorScheme.mockReturnValue('dark');
    device.addChangeListener.mock.lastCall[0]({ colorScheme: 'dark' });
    expect(theme.useThemeColorScheme()).toBe('dark');
    expect(first).toHaveBeenCalledTimes(2);
    expect(second).toHaveBeenCalledTimes(2);

    unsubscribeFirst();
    expect(device.removeAppearanceListener).not.toHaveBeenCalled();
    unsubscribeSecond();
    expect(device.removeAppearanceListener).toHaveBeenCalledTimes(1);
  });

  it('keeps the saved palette when a new preference cannot be written', async () => {
    device.getItem.mockReturnValue('dark');
    device.setItem.mockImplementation(() => { throw new Error('disk full'); });
    const theme = await import('./themePref');
    theme.setThemePref('light');
    expect(theme.getThemePref()).toBe('dark');
    expect(theme.useThemeColorScheme()).toBe('dark');
    expect(device.setColorScheme).toHaveBeenCalledExactlyOnceWith('dark');
    expect(device.alert).toHaveBeenCalledTimes(1);
  });
});

describe('mobile preferences at startup', () => {
  it('keeps a fresh installation’s normal defaults without a write', async () => {
    const { lock, home, haptics, motion, theme } = await preferences();
    expect(lock.isLockEnabled()).toBe(false);
    expect(home.useHomeAssetVisibility()[0]).toBe(false);
    expect(haptics.getHapticsEnabled()).toBe(true);
    expect(motion.useMotionPreference()[0]).toBe(false);
    expect(theme.getThemePref()).toBe('system');
    expect(device.setItem).not.toHaveBeenCalled();
  });

  it('protects balances and lock at launch when the settings database is unreadable', async () => {
    device.getItem.mockImplementation(() => { throw new Error('unreadable database'); });
    const { lock, home, haptics, motion, theme } = await preferences();
    expect(lock.isLockEnabled()).toBe(true);
    expect(home.useHomeAssetVisibility()[0]).toBe(true);
    expect(haptics.getHapticsEnabled()).toBe(false);
    expect(motion.useMotionPreference()[0]).toBe(true);
    expect(theme.getThemePref()).toBe('system');
    haptics.tick();
    haptics.success();
    expect(device.vibrate).not.toHaveBeenCalled();
    expect(device.setItem).not.toHaveBeenCalled();
    expect(device.alert).not.toHaveBeenCalled();
    device.authenticate.mockRejectedValue(new Error('auth unavailable'));
    await expect(lock.authenticate()).resolves.toBe(false);
  });

  it('can mask an already visible balance for this session when writes fail', async () => {
    const { home } = await preferences();
    device.setItem.mockImplementation(() => { throw new Error('disk full'); });
    home.useHomeAssetVisibility()[1]();
    expect(home.useHomeAssetVisibility()[0]).toBe(true);
    expect(device.alert).toHaveBeenCalledTimes(1);
  });

  it('keeps persisted preferences when an explicit settings write is denied', async () => {
    device.getItem.mockImplementation(key => key === 'dmm_haptics' ? 'off' : 'on');
    device.setItem.mockImplementation(() => { throw new Error('disk full'); });
    const { lock, home, haptics, motion } = await preferences();
    home.useHomeAssetVisibility()[1]();
    motion.useMotionPreference()[1](false);
    expect(haptics.setHapticsEnabled(true)).toBe(false);
    expect(await lock.setLockEnabled(false)).toBe(false);
    expect(home.useHomeAssetVisibility()[0]).toBe(true);
    expect(motion.useMotionPreference()[0]).toBe(true);
    expect(haptics.getHapticsEnabled()).toBe(false);
    expect(lock.isLockEnabled()).toBe(true);
    expect(device.alert).toHaveBeenCalledTimes(4);
  });
});
