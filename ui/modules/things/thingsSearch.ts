/*
* Copyright (c) 2022 Contributors to the Eclipse Foundation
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

/* eslint-disable require-jsdoc */
/* eslint-disable new-cap */
/* eslint-disable no-invalid-this */
/* eslint-disable arrow-parens */

import { JSONPath } from 'jsonpath-plus';

import * as API from '../api.js';
import * as Environments from '../environments/environments.js';
import * as Utils from '../utils.js';
import { sanitizeHTML } from '../utils.js';
import * as Fields from './fields.js';
import * as SearchNamespaces from './searchNamespaces.js';
import * as Things from './things.js';
import * as ThingsSSE from './thingsSSE.js';

export class ThingsSearchGlobalVars {
  public static lastSearch = '';
}

let theSearchCursor;

let latestRequest = 0;

const dom = {
  searchFilterCount: null,
  thingsTableHead: null,
  thingsTableBody: null,
  searchFilterEdit: null,
  favIcon: null,
};

const observers = [];
export function addChangeListener(observer) {
  observers.push(observer);
}
function notifyAll(thingIds = null, fields = null) {
  observers.forEach(observer => observer.call(null, thingIds, fields));
}


export async function ready() {
  Things.addChangeListener(onThingChanged);
  ThingsSSE.addChangeListener(updateTableRow);

  Utils.getAllElementsById(dom);

  dom.thingsTableBody.addEventListener('click', onThingsTableClicked);
}

function onThingsTableClicked(event) {
  if (event.target && event.target.nodeName === 'TD') {
    const row = event.target.parentNode;
    if (row.id === 'searchThingsMore') {
      row.style.pointerEvents = 'none';
      event.stopImmediatePropagation();
      searchThings(dom.searchFilterEdit.value, true);
    } else {
      if (Things.theThing && Things.theThing.thingId === row.id) {
        event.stopImmediatePropagation();
        Things.setTheThing(null);
      } else {
        Things.refreshThing(row.id, null);
      }
    }
  }
}

/**
 * Tests if the search filter is an RQL. If yes, things search is called otherwise just things get
 * @param {string} filter search filter string containing an RQL or a thingId
 * @param rqlFilterCallback a callback to invoke when the passed `filter` was a valid RQL statement
 */
export function searchTriggered(filter: string, rqlFilterCallback: () => void) {
  ThingsSearchGlobalVars.lastSearch = filter;
  const regex = /^(eq\(|ne\(|gt\(|ge\(|lt\(|le\(|in\(|like\(|ilike\(|exists\(|empty\(|and\(|or\(|not\().*/;
  if (filter === '' || regex.test(filter)) {
    searchThings(filter);
    rqlFilterCallback();
  } else {
    getThings([filter]);
  }
  let urlSearchParams = new URLSearchParams(window.location.search);
  if (urlSearchParams.get('filter') !== filter) {
    urlSearchParams.set('filter', filter);
    window.history.replaceState(null, null, `${window.location.pathname}?${urlSearchParams}`);
  }
}

/**
 * Gets the list of pinned things
 */
export function pinnedTriggered() {
  ThingsSearchGlobalVars.lastSearch = 'pinned';
  dom.searchFilterEdit.value = null;
  dom.favIcon.classList.replace('bi-star-fill', 'bi-star');
  getThings(Environments.current().pinnedThings);
}

/**
 * Performs the last search by the user using the last used filter.
 * If the user used pinned things last time, the pinned things are reloaded
 */
export function performLastSearch() {
  if (ThingsSearchGlobalVars.lastSearch === 'pinned') {
    pinnedTriggered();
  } else {
    searchTriggered(ThingsSearchGlobalVars.lastSearch, () => null);
  }
}

/**
 * Gets things from Ditto by thingIds and fills the UI with the result
 * @param {Array} thingIds Array of thingIds
 */
export function getThings(thingIds) {
  const request = ++latestRequest;
  dom.searchFilterCount.textContent = '';
  dom.thingsTableBody.textContent = '';
  const fieldsQueryParameter = Fields.getQueryParameter();
  if (thingIds.length > 0) {
    API.callDittoREST('GET',
        `/things?${fieldsQueryParameter}&ids=${thingIds}&option=sort(%2BthingId)`)
        .then((thingJsonArray) => {
          if (request !== latestRequest) {
            return;
          }
          fillThingsTable(thingJsonArray);
          dom.searchFilterCount.textContent = '#: ' + thingJsonArray.length;
          notifyAll(thingIds, fieldsQueryParameter);
        })
        .catch((error) => {
          if (request !== latestRequest) {
            return;
          }
          resetAndClearViews();
          notifyAll();
        });
  } else {
    resetAndClearViews();
    notifyAll();
  }
}

function resetAndClearViews(retainThing = false) {
  theSearchCursor = null;
  dom.searchFilterCount.textContent = '';
  dom.thingsTableHead.textContent = '';
  dom.thingsTableBody.textContent = '';
  if (!retainThing) {
    Things.setTheThing(null);
  }
}

export function availableSearchNamespaces(): string[] {
  return SearchNamespaces.parseValidNamespaces(Environments.current().searchNamespaces);
}

export function activeSearchNamespaces(): string[] {
  return SearchNamespaces.activeNamespaces(availableSearchNamespaces(), Environments.current().selectedSearchNamespaces);
}

/**
 * Calls Ditto search API to perform a count and adds the count to the UI.
 * @param {string} filter Ditto search filter (rql)
 * @param {string[]} namespaces namespaces to count in
 * @param {number} request the search request the count belongs to
 */
function countThings(filter: string, namespaces: string[], request: number) {
  dom.searchFilterCount.textContent = '';
  const queryParameters = [
    (filter && filter !== '') ? 'filter=' + encodeURIComponent(filter) : '',
    SearchNamespaces.namespacesQueryParameter(namespaces),
  ].filter((parameter) => parameter !== '');
  API.callDittoREST('GET',
    '/search/things/count' + (queryParameters.length > 0 ? '?' + queryParameters.join('&') : ''), null, null
  ).then((countResult) => {
    if (request !== latestRequest) {
      return;
    }
    dom.searchFilterCount.textContent = '#: ' + countResult;
  }).catch((error) => {
    if (request === latestRequest) {
      notifyAll();
    }
  });
}

/**
 * Calls Ditto search api and fills UI with the result
 * @param {string} filter Ditto search filter (rql)
 * @param {boolean} isMore (optional) use cursor from previous search for additional pages
 */
function searchThings(filter: string, isMore = false) {
  document.body.style.cursor = 'progress';

  const request = isMore ? latestRequest : ++latestRequest;
  const namespaces = activeSearchNamespaces();
  const namespacesQueryParameter = SearchNamespaces.namespacesQueryParameter(namespaces);
  const fieldsQueryParameter = Fields.getQueryParameter();
  API.callDittoREST('GET',
      '/search/things?' + fieldsQueryParameter +
      ((filter && filter !== '') ? '&filter=' + encodeURIComponent(filter) : '') +
      (namespacesQueryParameter !== '' ? '&' + namespacesQueryParameter : '') +
      '&option=sort(%2BthingId)' +
      // ',size(3)' +
      (isMore ? ',cursor(' + theSearchCursor + ')' : ''), null, null
  ).then((searchResult) => {
    if (request !== latestRequest) {
      return;
    }
    if (isMore) {
      removeMoreFromThingList();
    } else {
      countThings(filter, namespaces, request);
      resetAndClearViews(true);
    }
    fillThingsTable(searchResult.items);
    checkMorePages(searchResult);
    if (!isMore) {
      notifyAll(searchResult.items.map(thingJson => thingJson.thingId), fieldsQueryParameter);
    }
  }).catch((error) => {
    if (request !== latestRequest) {
      return;
    }
    resetAndClearViews();
    notifyAll();
  }).finally(() => {
    document.body.style.cursor = 'default';
  });

  function checkMorePages(searchResult) {
    if (searchResult['cursor']) {
      addMoreToThingList();
      theSearchCursor = searchResult.cursor;
    } else {
      theSearchCursor = null;
    }
  }

  function addMoreToThingList() {
    const moreCell = dom.thingsTableBody.insertRow().insertCell(-1);
    moreCell.textContent = 'load more...';
    moreCell.colSpan = dom.thingsTableBody.rows[0].childElementCount;
    moreCell.style.textAlign = 'center';
    moreCell.style.cursor = 'pointer';
    moreCell.disabled = true;
    moreCell.style.color = '#3a8c9a';
    moreCell.parentNode.id = 'searchThingsMore';
  }
}

/**
 * remove the "more" line from the things table
 */
export function removeMoreFromThingList() {
  const moreRow = document.getElementById('searchThingsMore');
  if (moreRow) {
    moreRow.parentNode.removeChild(moreRow);
  }
}


/**
 * Fills the things table UI with the given things
 * @param {Array} thingsList Array of thing json objects
 */
function fillThingsTable(thingsList: any[]) {
  const activeFields = Environments.current().fieldList.filter((f) => f.active);
  fillHeaderRow();
  let thingSelected = false;
  thingsList.forEach((item, t) => {
    const row = dom.thingsTableBody.insertRow();
    fillBodyRow(row, item);
  });
  if (!thingSelected) {
    Things.setTheThing(null);
  }

  function fillHeaderRow() {
    dom.thingsTableHead.textContent = '';
    // Utils.addCheckboxToRow(dom.thingsTableHead, 'checkboxHead', false, null);
    Utils.insertHeaderCell(dom.thingsTableHead, '');
    Utils.insertHeaderCell(dom.thingsTableHead, 'Thing ID');
    activeFields.forEach((field) => {
      Utils.insertHeaderCell(dom.thingsTableHead, field['label'] ? field.label : field.path);
    });
  }

  function fillBodyRow(row, item) {
    row.id = item.thingId;
    if (Things.theThing && (item.thingId === Things.theThing.thingId)) {
      thingSelected = true;
      row.classList.add('table-active');
    }
    Utils.addCheckboxToRow(
        row,
        item.thingId,
        Environments.current().pinnedThings.includes(item.thingId),
        false,
        togglePinnedThing,
    );
    Utils.addCellToRow(row, beautifyId(item.thingId), item.thingId);
    activeFields.forEach((field) => {
      let path = field.path.replace(/\//g, '.');
      if (path.charAt(0) !== '.') {
        path = '$.' + path;
      }
      const elem = JSONPath({
        json: item,
        path: path,
      }) as any[];
      Utils.addCellToRow(row, elem.length !== 0 ? elem[0] : '').setAttribute('jsonPath', path);
    });
  }

  function beautifyId(longId) {
    const uuidRegex = /([0-9a-f]{7})[0-9a-f]-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g;
    let result = longId;
    if (Environments.current()['shortenUUID']) {
      result = result.replace(uuidRegex, '$1');
    }
    if (Environments.current()['defaultNamespace']) {
      result = result.replace(Environments.current()['defaultNamespace'], 'dn');
    }
    return result;
  }
}

async function togglePinnedThing(evt) {
  if (evt.target.checked) {
    Environments.current().pinnedThings.push(this.id);
  } else {
    const index = Environments.current().pinnedThings.indexOf(this.id);
    if (index > -1) {
      Environments.current().pinnedThings.splice(index, 1);
    }
  }
  await Environments.environmentsJsonChanged(false, 'pinnedThings');
}

function onThingChanged(thingJson) {
  if (!thingJson) {
    Utils.tableAdjustSelection(dom.thingsTableBody, () => false);
  }
}

export function updateTableRow(thingUpdateJson) {
  const row = document.getElementById(thingUpdateJson.thingId) as HTMLTableRowElement;
  console.assert(row !== null, 'Unexpected thingId for table update. thingId was not loaded before');
  Array.from(row.cells).forEach((cell) => {
    const path = cell.getAttribute('jsonPath');
    if (path) {
      const elem = JSONPath({
        json: thingUpdateJson,
        path: path,
      }) as any[];
      if (elem.length !== 0) {
        cell.innerHTML = sanitizeHTML(elem[0]);
      }
    }
  });
}
