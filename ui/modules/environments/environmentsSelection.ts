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
 * Where the environments are persisted and how the active one is selected via URL. Shared by the environments module
 * and the early theme initialization (theme-init.ts), which must not import environments.ts as that one manipulates
 * the DOM when it is loaded.
 */

/** The local storage key under which the environments are persisted */
export const ENVIRONMENTS_STORAGE_KEY = 'ditto-ui-env';

/** The URL query parameter selecting the active environment */
export const URL_PRIMARY_ENVIRONMENT_NAME = 'primaryEnvironmentName';

/** The URL query parameter of the OIDC callback holding the state, which preserves the UI's URL query parameters */
const OIDC_CALLBACK_STATE = 'state';

/**
 * Extracts the UI's URL query parameters which were preserved in the OIDC state across an SSO redirect.
 * The state has the format "<oidc-state>;<base64 encoded URL query parameters>".
 * @param {URLSearchParams} urlSearchParams the URL query parameters of the current page
 * @return {URLSearchParams | null} the preserved URL query parameters, or null if there are none
 */
export function preservedQueryParamsOfOidcState(urlSearchParams: URLSearchParams): URLSearchParams | null {
  const stateAndUrlState = urlSearchParams.get(OIDC_CALLBACK_STATE)?.split(';');
  if (!stateAndUrlState || stateAndUrlState.length < 2) {
    return null;
  }
  try {
    return new URLSearchParams(atob(stateAndUrlState[1])); // base64 encoded to also support e.g. "&"
  } catch (err) {
    return null;
  }
}

/**
 * Determines the name of the environment selected via URL: either directly via query parameter or, after an SSO
 * redirect, via the query parameters preserved in the OIDC state.
 * @param {URLSearchParams} urlSearchParams the URL query parameters of the current page
 * @return {string | null} the selected environment name, or null if none is selected via URL
 */
export function primaryEnvironmentNameOfUrl(urlSearchParams: URLSearchParams): string | null {
  return urlSearchParams.get(URL_PRIMARY_ENVIRONMENT_NAME) ||
      preservedQueryParamsOfOidcState(urlSearchParams)?.get(URL_PRIMARY_ENVIRONMENT_NAME) ||
      null;
}
