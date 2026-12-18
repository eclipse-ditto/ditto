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

/**
 * Add a drop down item or header to a Bootstrap dropdown.
 *
 * Label and value may contain data of Things (e.g. attribute keys or feature IDs), so they are set via DOM APIs
 * (text content and data attribute) and are never parsed as HTML.
 *
 * @param {HTMLUListElement} target target element
 * @param {string} label label of the item for the drop down, shown as text
 * @param {boolean} isHeader (optional) true to add a header line
 * @param {string} value (optional) additional data tag (data-value) for the drop down item
 */
export function addDropDownEntry(target: HTMLUListElement, label: string, isHeader: boolean = false, value?: string) {
  const li = document.createElement('li');
  const entry = document.createElement(isHeader ? 'h6' : 'a');
  entry.classList.add(isHeader ? 'dropdown-header' : 'dropdown-item');
  if (value !== undefined) {
    entry.dataset.value = value;
  }
  entry.textContent = label;
  li.appendChild(entry);
  target.appendChild(li);
}
