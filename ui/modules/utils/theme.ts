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

/*
 * Light/dark mode of the UI. The theme is configured per environment ("theme" field) and applied via Bootstrap's
 * "data-bs-theme" attribute on the <html> element. Ace editors registered here follow the theme as well.
 *
 * This module is also bundled into the small, synchronously loaded "theme-init.js", so it must not have side effects
 * when loaded and must not import modules which have.
 */

/** The theme setting of an environment */
export enum ThemeSetting {
  /** Follow the light/dark setting of the operating system */
  auto = 'auto',
  light = 'light',
  dark = 'dark',
}

/** The theme actually applied to the UI */
export type Theme = 'light' | 'dark';

export const DEFAULT_THEME_SETTING = ThemeSetting.auto;

const LIGHT_ACE_THEME = 'ace/theme/textmate';
const DARK_ACE_THEME = 'ace/theme/tomorrow_night';
const PREFERS_DARK_QUERY = '(prefers-color-scheme: dark)';

/** null until the first applyThemeSetting - until then, the theme applied by theme-init.js is the current one */
let currentSetting: ThemeSetting | null = null;
let systemThemeWatched = false;
const aceEditors = new Set<any>();

/**
 * @param {unknown} value the configured value, e.g. from an environment
 * @return {boolean} whether the value is absent (meaning the default) or a valid theme setting
 */
export function isValidThemeSetting(value: unknown): boolean {
  return value === undefined || value === null || Object.values(ThemeSetting).includes(value as ThemeSetting);
}

/**
 * Converts a configured theme setting into a valid ThemeSetting, falling back to the default for unknown values.
 * @param {unknown} value the configured value, e.g. from an environment
 * @return {ThemeSetting} the valid theme setting
 */
export function normalizeThemeSetting(value: unknown): ThemeSetting {
  return Object.values(ThemeSetting).includes(value as ThemeSetting) ? value as ThemeSetting : DEFAULT_THEME_SETTING;
}

/**
 * Resolves the theme to apply for a theme setting.
 * @param {ThemeSetting} setting the theme setting
 * @param {boolean} systemPrefersDark whether the operating system is in dark mode
 * @return {Theme} the theme to apply
 */
export function resolveTheme(setting: ThemeSetting, systemPrefersDark: boolean): Theme {
  switch (setting) {
    case ThemeSetting.light:
      return 'light';
    case ThemeSetting.dark:
      return 'dark';
    default:
      return systemPrefersDark ? 'dark' : 'light';
  }
}

/**
 * Determines the theme setting of the environment which will become active, based on the environments persisted in
 * local storage. Used to apply the theme before the page is rendered, before the environments are loaded.
 * @param {string | null} storedEnvironments the JSON of the environments from local storage
 * @param {string | null} primaryEnvironmentName the environment name selected via URL parameter
 * @return {ThemeSetting} the theme setting of that environment, or the default one
 */
export function themeSettingOfStoredEnvironments(storedEnvironments: string | null,
    primaryEnvironmentName: string | null): ThemeSetting {
  try {
    const environments = storedEnvironments ? JSON.parse(storedEnvironments) : null;
    if (!environments || typeof environments !== 'object') {
      return DEFAULT_THEME_SETTING;
    }
    const name = primaryEnvironmentName && environments[primaryEnvironmentName] ?
        primaryEnvironmentName : Object.keys(environments)[0];
    return normalizeThemeSetting(name ? environments[name]?.theme : undefined);
  } catch (err) {
    return DEFAULT_THEME_SETTING;
  }
}

/**
 * Applies a theme setting to the UI. With "auto", the UI follows changes of the operating system's setting.
 * @param {unknown} setting the theme setting, e.g. from the current environment
 */
export function applyThemeSetting(setting: unknown) {
  currentSetting = normalizeThemeSetting(setting);
  watchSystemTheme();
  updateTheme();
}

/**
 * Applies the theme without watching for changes of the operating system's setting, for the early initialization.
 * @param {unknown} setting the theme setting
 */
export function applyThemeAttribute(setting: unknown) {
  document.documentElement.setAttribute('data-bs-theme',
      resolveTheme(normalizeThemeSetting(setting), systemPrefersDark()));
}

/**
 * @return {Theme} the theme currently applied to the UI
 */
export function currentTheme(): Theme {
  if (currentSetting === null) {
    return themeOfDocument() ?? resolveTheme(DEFAULT_THEME_SETTING, systemPrefersDark());
  }
  return resolveTheme(currentSetting, systemPrefersDark());
}

/**
 * Lets an ace editor follow the theme of the UI.
 * @param {*} editor the ace editor
 */
export function registerAceEditor(editor) {
  aceEditors.add(editor);
  editor.on?.('destroy', () => aceEditors.delete(editor));
  applyAceTheme(editor, currentTheme());
}

function updateTheme() {
  const theme = currentTheme();
  if (themeOfDocument() !== theme) {
    document.documentElement.setAttribute('data-bs-theme', theme);
  }
  aceEditors.forEach((editor) => applyAceTheme(editor, theme));
}

function applyAceTheme(editor, theme: Theme) {
  const aceTheme = aceThemeFor(theme);
  // setTheme re-renders the editor even when the theme does not change
  if (editor.getTheme() !== aceTheme) {
    editor.setTheme(aceTheme);
  }
}

function themeOfDocument(): Theme | null {
  const theme = document.documentElement.getAttribute('data-bs-theme');
  return theme === 'light' || theme === 'dark' ? theme : null;
}

function aceThemeFor(theme: Theme): string {
  return theme === 'dark' ? DARK_ACE_THEME : LIGHT_ACE_THEME;
}

function systemPrefersDark(): boolean {
  return typeof window !== 'undefined' && !!window.matchMedia?.(PREFERS_DARK_QUERY).matches;
}

function watchSystemTheme() {
  if (!systemThemeWatched && typeof window !== 'undefined' && window.matchMedia) {
    systemThemeWatched = true;
    const onSystemThemeChange = () => {
      if (currentSetting === ThemeSetting.auto) {
        updateTheme();
      }
    };
    const mediaQuery = window.matchMedia(PREFERS_DARK_QUERY);
    if (mediaQuery.addEventListener) {
      mediaQuery.addEventListener('change', onSystemThemeChange);
    } else {
      // Safari < 14
      mediaQuery.addListener(onSystemThemeChange);
    }
  }
}
