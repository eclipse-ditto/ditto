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
import { createToastElement, ToastType } from '../../modules/utils/toast';

/**
 * Minimal stand-in for DOM elements (the tests run in the "node" environment). Assigning HTML via "innerHTML" or
 * "outerHTML" fails the test, as toasts must never be built from HTML strings.
 */
class FakeElement {
  readonly tagName: string;
  readonly children: FakeElement[] = [];
  readonly classes: string[] = [];
  readonly classList = {add: (...names: string[]) => this.classes.push(...names)};
  readonly attributes: Record<string, string> = {};
  textContent = '';

  constructor(tagName: string) {
    this.tagName = tagName;
  }

  set innerHTML(html: string) {
    throw new Error(`innerHTML must not be used, got: ${html}`);
  }

  set outerHTML(html: string) {
    throw new Error(`outerHTML must not be used, got: ${html}`);
  }

  setAttribute(name: string, value: string) {
    this.attributes[name] = value;
  }

  appendChild(child: FakeElement) {
    this.children.push(child);
    return child;
  }
}

const XSS = '<img src=x onerror=window.__pwned=1>';

function toFake(element: HTMLElement): FakeElement {
  return element as unknown as FakeElement;
}

function partsOf(toast: HTMLDivElement) {
  const root = toFake(toast);
  expect(root.tagName).toBe('div');
  expect(root.classes).toEqual(['toast']);
  expect(root.children).toHaveLength(2);
  const [header, body] = root.children;
  expect(header.children.map((child) => child.tagName)).toEqual(['i', 'strong', 'small', 'button']);
  const [icon, headerText, statusText, closeButton] = header.children;
  return {header, icon, headerText, statusText, closeButton, body};
}

let previousDocument: any;

beforeAll(() => {
  previousDocument = (globalThis as any).document;
  (globalThis as any).document = {createElement: (tagName: string) => new FakeElement(tagName)};
});

afterAll(() => {
  (globalThis as any).document = previousDocument;
});

describe('createToastElement', () => {

  test('shows a status containing HTML as text', () => {
    const parts = partsOf(createToastElement(ToastType.ERROR, 'x', 'Bad Request', XSS));

    expect(parts.statusText.textContent).toBe(XSS);
    expect(parts.statusText.children).toHaveLength(0);
  });

  test('shows header and message containing HTML as text', () => {
    const parts = partsOf(createToastElement(ToastType.ERROR, `description ${XSS}`, `header ${XSS}`, 400));

    expect(parts.headerText.textContent).toBe(`header ${XSS}`);
    expect(parts.headerText.children).toHaveLength(0);
    expect(parts.body.textContent).toBe(`description ${XSS}`);
    expect(parts.body.children).toHaveLength(0);
    expect(parts.statusText.textContent).toBe('400');
  });

  test('builds an error toast', () => {
    const parts = partsOf(createToastElement(ToastType.ERROR, 'The Thing could not be found.', 'Not Found', 404));

    expect(parts.header.classes).toEqual(['toast-header', 'toast-header-warn', 'alert-danger']);
    expect(parts.icon.classes).toEqual(['bi', 'me-2', 'bi-exclamation-triangle-fill']);
    expect(parts.headerText.classes).toEqual(['me-auto']);
    expect(parts.headerText.textContent).toBe('Not Found');
    expect(parts.statusText.textContent).toBe('404');
    expect(parts.closeButton.classes).toEqual(['btn-close']);
    expect(parts.closeButton.attributes).toEqual({'type': 'button', 'data-bs-dismiss': 'toast', 'aria-label': 'Close'});
    expect(parts.body.classes).toEqual(['toast-body']);
    expect(parts.body.textContent).toBe('The Thing could not be found.');
  });

  test('builds an info toast without status', () => {
    const parts = partsOf(createToastElement(ToastType.INFO, 'You are already logged in', 'Info'));

    expect(parts.header.classes).toEqual(['toast-header', 'toast-header-info']);
    expect(parts.icon.classes).toEqual(['bi', 'me-2', 'bi-info-circle-fill']);
    expect(parts.headerText.textContent).toBe('Info');
    expect(parts.statusText.textContent).toBe('');
    expect(parts.body.textContent).toBe('You are already logged in');
  });

  test('shows non-string values as text', () => {
    const parts = partsOf(createToastElement(ToastType.ERROR, new Error('boom'), undefined, null));

    expect(parts.body.textContent).toBe('Error: boom');
    expect(parts.headerText.textContent).toBe('');
    expect(parts.statusText.textContent).toBe('');
  });
});
