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
 * Loaded synchronously in the <head> of index.html to apply the light/dark theme of the environment persisted in
 * local storage before the page is rendered, avoiding a flash of the light theme. The main bundle applies the theme
 * of the actually loaded environment afterwards.
 */
import { ENVIRONMENTS_STORAGE_KEY, primaryEnvironmentNameOfUrl } from './modules/environments/environmentsSelection.js';
import { applyThemeAttribute, themeSettingOfStoredEnvironments } from './modules/utils/theme.js';

let storedEnvironments: string | null = null;
try {
  storedEnvironments = localStorage.getItem(ENVIRONMENTS_STORAGE_KEY);
} catch (err) {
  // local storage not accessible - apply the default theme
}
applyThemeAttribute(themeSettingOfStoredEnvironments(storedEnvironments,
    primaryEnvironmentNameOfUrl(new URLSearchParams(window.location.search))));
