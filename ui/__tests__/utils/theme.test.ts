/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */

import {
  DEFAULT_THEME_SETTING,
  isValidThemeSetting,
  normalizeThemeSetting,
  resolveTheme,
  ThemeSetting,
  themeSettingOfStoredEnvironments,
} from '../../modules/utils/theme';

describe('normalizeThemeSetting', () => {
  it('keeps valid settings', () => {
    expect(normalizeThemeSetting('auto')).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting('light')).toBe(ThemeSetting.light);
    expect(normalizeThemeSetting('dark')).toBe(ThemeSetting.dark);
  });

  it('falls back to the default "auto" for absent or unknown settings', () => {
    expect(DEFAULT_THEME_SETTING).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting(undefined)).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting(null)).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting('')).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting('Dark')).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting('solarized')).toBe(ThemeSetting.auto);
    expect(normalizeThemeSetting(42)).toBe(ThemeSetting.auto);
  });
});

describe('isValidThemeSetting', () => {
  it('accepts absent settings and the known settings', () => {
    expect(isValidThemeSetting(undefined)).toBe(true);
    expect(isValidThemeSetting(null)).toBe(true);
    expect(isValidThemeSetting('auto')).toBe(true);
    expect(isValidThemeSetting('light')).toBe(true);
    expect(isValidThemeSetting('dark')).toBe(true);
  });

  it('rejects unknown settings', () => {
    expect(isValidThemeSetting('')).toBe(false);
    expect(isValidThemeSetting('Dark')).toBe(false);
    expect(isValidThemeSetting('night')).toBe(false);
    expect(isValidThemeSetting(true)).toBe(false);
  });
});

describe('resolveTheme', () => {
  it('applies explicit settings regardless of the operating system', () => {
    expect(resolveTheme(ThemeSetting.light, true)).toBe('light');
    expect(resolveTheme(ThemeSetting.light, false)).toBe('light');
    expect(resolveTheme(ThemeSetting.dark, true)).toBe('dark');
    expect(resolveTheme(ThemeSetting.dark, false)).toBe('dark');
  });

  it('follows the operating system for "auto"', () => {
    expect(resolveTheme(ThemeSetting.auto, true)).toBe('dark');
    expect(resolveTheme(ThemeSetting.auto, false)).toBe('light');
  });
});

describe('themeSettingOfStoredEnvironments', () => {
  const stored = JSON.stringify({
    first: {api_uri: 'https://first', theme: 'light'},
    second: {api_uri: 'https://second', theme: 'dark'},
    third: {api_uri: 'https://third'},
  });

  it('uses the environment selected via URL parameter', () => {
    expect(themeSettingOfStoredEnvironments(stored, 'second')).toBe(ThemeSetting.dark);
    expect(themeSettingOfStoredEnvironments(stored, 'third')).toBe(ThemeSetting.auto);
  });

  it('uses the first environment without or with an unknown URL parameter', () => {
    expect(themeSettingOfStoredEnvironments(stored, null)).toBe(ThemeSetting.light);
    expect(themeSettingOfStoredEnvironments(stored, 'unknown')).toBe(ThemeSetting.light);
  });

  it('falls back to the default without usable stored environments', () => {
    expect(themeSettingOfStoredEnvironments(null, 'first')).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments('', null)).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments('{}', null)).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments('null', null)).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments('not json', null)).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments(JSON.stringify({env: null}), 'env')).toBe(ThemeSetting.auto);
    expect(themeSettingOfStoredEnvironments(JSON.stringify({env: {theme: 'purple'}}), 'env'))
        .toBe(ThemeSetting.auto);
  });
});
