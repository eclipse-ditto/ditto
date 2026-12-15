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
  preservedQueryParamsOfOidcState,
  primaryEnvironmentNameOfUrl,
} from '../../modules/environments/environmentsSelection';

function oidcState(preservedQuery: string): string {
  return `abc123;${btoa(preservedQuery)}`;
}

describe('preservedQueryParamsOfOidcState', () => {
  it('decodes the query parameters preserved in the OIDC state', () => {
    const params = new URLSearchParams({
      code: 'xyz',
      state: oidcState('primaryEnvironmentName=prod&oidcProvider=keycloak'),
    });
    const preserved = preservedQueryParamsOfOidcState(params);
    expect(preserved.get('primaryEnvironmentName')).toBe('prod');
    expect(preserved.get('oidcProvider')).toBe('keycloak');
  });

  it('returns null without preserved query parameters', () => {
    expect(preservedQueryParamsOfOidcState(new URLSearchParams())).toBeNull();
    expect(preservedQueryParamsOfOidcState(new URLSearchParams({state: 'abc123'}))).toBeNull();
  });

  it('returns null for invalid base64', () => {
    expect(preservedQueryParamsOfOidcState(new URLSearchParams({state: 'abc123;%%%not-base64'}))).toBeNull();
  });
});

describe('primaryEnvironmentNameOfUrl', () => {
  it('prefers the query parameter', () => {
    const params = new URLSearchParams({
      primaryEnvironmentName: 'dev',
      state: oidcState('primaryEnvironmentName=prod'),
    });
    expect(primaryEnvironmentNameOfUrl(params)).toBe('dev');
  });

  it('falls back to the environment preserved in the OIDC state', () => {
    const params = new URLSearchParams({state: oidcState('primaryEnvironmentName=prod')});
    expect(primaryEnvironmentNameOfUrl(params)).toBe('prod');
  });

  it('returns null if no environment is selected via URL', () => {
    expect(primaryEnvironmentNameOfUrl(new URLSearchParams())).toBeNull();
    expect(primaryEnvironmentNameOfUrl(new URLSearchParams({primaryEnvironmentName: ''}))).toBeNull();
    expect(primaryEnvironmentNameOfUrl(new URLSearchParams({state: oidcState('namespaces=a')}))).toBeNull();
  });
});
