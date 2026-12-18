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

export enum ToastType {
  INFO = 'info',
  ERROR = 'error',
}

/**
 * Creates the element of a Bootstrap toast.
 *
 * Message, header and status may contain data of HTTP responses (e.g. the response of a device to a live message),
 * so they are set as text content and are never parsed as HTML.
 *
 * @param {ToastType} type the type of the toast
 * @param {any} message the message, shown as text in the body of the toast
 * @param {any} header the header, shown as text
 * @param {any} status (optional) the status, shown as text next to the header
 * @return {HTMLDivElement} the toast element
 */
export function createToastElement(type: ToastType, message: any, header: any, status: any = ''): HTMLDivElement {
  const toast = document.createElement('div');
  toast.classList.add('toast');

  const toastHeader = document.createElement('div');
  if (type === ToastType.ERROR) {
    toastHeader.classList.add('toast-header', 'toast-header-warn', 'alert-danger');
  } else {
    toastHeader.classList.add('toast-header', 'toast-header-info');
  }

  const icon = document.createElement('i');
  icon.classList.add('bi', 'me-2', type === ToastType.ERROR ? 'bi-exclamation-triangle-fill' : 'bi-info-circle-fill');
  toastHeader.appendChild(icon);

  const headerText = document.createElement('strong');
  headerText.classList.add('me-auto');
  headerText.textContent = asText(header);
  toastHeader.appendChild(headerText);

  const statusText = document.createElement('small');
  statusText.textContent = asText(status);
  toastHeader.appendChild(statusText);

  const closeButton = document.createElement('button');
  closeButton.classList.add('btn-close');
  closeButton.setAttribute('type', 'button');
  closeButton.setAttribute('data-bs-dismiss', 'toast');
  closeButton.setAttribute('aria-label', 'Close');
  toastHeader.appendChild(closeButton);

  toast.appendChild(toastHeader);

  const body = document.createElement('div');
  body.classList.add('toast-body');
  body.textContent = asText(message);
  toast.appendChild(body);

  return toast;
}

function asText(value: any): string {
  return value === undefined || value === null ? '' : String(value);
}
