/*
 * Copyright (c) 2024 Contributors to the Eclipse Foundation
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

import { JSONPath } from 'jsonpath-plus';
import { BasicFilters, Term, FilterType, escapeRegExp } from "../../modules/utils/basicFilters";

describe("create JSONpath", () => {
  test("One property equals one keyword", () => {
    expect(new BasicFilters()
        .addPropEq('quick', 'brown')
        .createJsonPath())
        .toBe('$[?(@.quick=="brown")]');
  });

  test("One property equals two keywords", () => {
    expect(new BasicFilters()
        .addPropEq('quick', 'brown')
        .addPropEq('quick', 'fox')
        .createJsonPath())
      .toBe('$[?(@.quick=="fox"||@.quick=="brown")]');
  });

  test("Two properties equal a keyword", () => {
    expect(new BasicFilters()
        .addPropEq('quick', 'brown')
        .addPropEq('jumps', 'fox')
        .createJsonPath())
      .toBe('$[?((@.quick=="brown")&&(@.jumps=="fox"))]');
  });

  test("One property like one keyword", () => {
    expect(new BasicFilters()
        .addPropLike('quick', 'brown')
        .createJsonPath())
        .toBe('$[?(/brown/.test(@.quick))]');
  });

  test("One property like two keywords", () => {
    expect(new BasicFilters()
        .addPropLike('quick', 'brown')
        .addPropLike('quick', 'fox')
        .createJsonPath())
        .toBe('$[?(/fox/.test(@.quick)||/brown/.test(@.quick))]');
  });

  test("Two properties like a keyword", () => {
    expect(new BasicFilters()
        .addPropLike('quick', 'brown')
        .addPropLike('jumps', 'fox')
        .createJsonPath())
      .toBe('$[?((/brown/.test(@.quick))&&(/fox/.test(@.jumps)))]');
  });

  test("Full like keyword", () => {
    expect(new BasicFilters()
        .setAllLike('quick')
        .createJsonPath())
      .toBe('$[?(/quick/.test(JSON.stringify(@)))]');
  });

  test("Full like keyword and one property equals", () => {
    expect(new BasicFilters()
        .setAllLike('fox')
        .addPropEq('quick', 'brown')
        .createJsonPath())
      .toBe('$[?((/fox/.test(JSON.stringify(@)))&&(@.quick=="brown"))]');
  });

  test("One property equals one property like", () => {
    expect(new BasicFilters()
        .addPropEq('quick', 'brown')
        .addPropLike('jumps', 'fox')
        .createJsonPath())
      .toBe('$[?((@.quick=="brown")&&(/fox/.test(@.jumps)))]');
  });

  test("One property equals one property like and full search", () => {
    expect(new BasicFilters()
        .setAllLike('dog')
        .addPropEq('quick', 'brown')
        .addPropLike('jumps', 'fox')
        .createJsonPath())
      .toBe('$[?((/dog/.test(JSON.stringify(@)))&&(@.quick=="brown")&&(/fox/.test(@.jumps)))]');
  });

  test("One property like one keyword escaped", () => {
    expect(new BasicFilters()
        .addPropLike('quick', '/features/brown')
        .createJsonPath())
        .toBe('$[?(/\\/features\\/brown/.test(@.quick))]');
  });

});

describe("Term from string", () => {
  test("Property equals", () => {
    expect(Term.fromString('quick:brown'))
        .toEqual(new Term(FilterType.PROP_EQ, 'brown', 'quick'))
  });

  test("Property like", () => {
    expect(Term.fromString('quick~brown'))
        .toEqual(new Term(FilterType.PROP_LIKE, 'brown', 'quick'))
  });

  test("Find in root", () => {
    expect(Term.fromString('quick'))
        .toEqual(new Term(FilterType.PROP_LIKE, 'quick'))
  });
});
describe("Property path filter", () => {

  const paths = [
    '/attributes/temp',
    '/attributes/temp/unit',
    '/attributes/temperature',
    '/attributes/temp1',
    '/attributes/temp(1)',
    '/attributes/temp.1',
    '/attributes/a(',
    '/attributes/a\\b',
    '/features/temp',
    '/x/attributes/temp',
  ];

  function matchingPaths(...filterPaths: string[]): string[] {
    const filters = new BasicFilters();
    filterPaths.forEach((path) => filters.addOrUpdate(new Term(FilterType.PROP_PATH, path, '_context.path', 'Path')));
    const items = paths.map((path) => ({_context: {path}}));
    return (JSONPath({path: filters.createJsonPath(), json: items}) as any[]).map((item) => item._context.path);
  }

  test("matches the path and paths below it, but no other path with the same prefix", () => {
    expect(matchingPaths('/attributes/temp')).toEqual(['/attributes/temp', '/attributes/temp/unit']);
  });

  test("matches keys with regular expression characters literally", () => {
    expect(matchingPaths('/attributes/temp(1)')).toEqual(['/attributes/temp(1)']);
    expect(matchingPaths('/attributes/temp.1')).toEqual(['/attributes/temp.1']);
  });

  test("matches keys that are invalid regular expressions", () => {
    expect(matchingPaths('/attributes/a(')).toEqual(['/attributes/a(']);
    expect(matchingPaths('/attributes/a\\b')).toEqual(['/attributes/a\\b']);
  });

  test("matches any of several paths", () => {
    expect(matchingPaths('/attributes/temp1', '/features/temp')).toEqual(['/attributes/temp1', '/features/temp']);
  });

  test("does not interpret a key that is a regular expression", () => {
    expect(matchingPaths('/attributes/(a|a)*b')).toEqual([]);
  });

  test("shows the path as is", () => {
    expect(new Term(FilterType.PROP_PATH, '/attributes/a\\b(1)', '_context.path', 'Path').toString())
        .toBe('Path~/attributes/a\\b(1)');
  });

  test("survives the JSON round trip of the filter drop down", () => {
    const term = new Term(FilterType.PROP_PATH, '/attributes/temp(1)', '_context.path', 'Path');
    expect(Term.fromJSON(JSON.parse(JSON.stringify(term)))).toEqual(term);
  });

  test("escapes all special characters of regular expressions", () => {
    const special = '.*+?^${}()|[]\\/';
    expect(new RegExp(`^${escapeRegExp(special)}$`).test(special)).toBe(true);
  });
});
