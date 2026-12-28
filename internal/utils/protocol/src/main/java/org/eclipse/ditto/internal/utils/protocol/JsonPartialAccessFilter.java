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
package org.eclipse.ditto.internal.utils.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import javax.annotation.Nullable;

import org.eclipse.ditto.json.JsonArray;
import org.eclipse.ditto.json.JsonArrayBuilder;
import org.eclipse.ditto.json.JsonCollectors;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonField;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonObjectBuilder;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;

/**
 * Shared utility for filtering JSON objects based on partial access paths.
 * Used by both Gateway (SSE) and Connectivity (Kafka/WebSocket) services.
 * <p>
 * As in the JSON view of the policy enforcer, array indexes are not part of the paths: a path below an array applies
 * to the fields of every JSON object in the array.
 */
final class JsonPartialAccessFilter {

    private static final JsonPointer ROOT_PATH = JsonPointer.empty();

    private static final String SUBJECTS_KEY = "subjects";
    private static final String PATHS_KEY = "paths";

    private JsonPartialAccessFilter() {
        // No instantiation
    }

    /**
     * Expands an IndexedPartialAccessPaths into a map of subject IDs to their accessible paths.
     *
     * @param indexed the indexed partial access paths
     * @return map of subject IDs to accessible paths, including subjects without any accessible path
     */
    public static Map<String, List<JsonPointer>> expandIndexed(final IndexedPartialAccessPaths indexed) {
        if (indexed == null || indexed.subjects().isEmpty()) {
            return Map.of();
        }

        final Map<String, List<JsonPointer>> subjectMap = new LinkedHashMap<>();
        indexed.subjects().forEach(subject -> subjectMap.put(subject, new ArrayList<>()));

        for (final Map.Entry<JsonPointer, List<Integer>> entry : indexed.paths().entrySet()) {
            final JsonPointer pointer = entry.getKey();
            for (final Integer idx : entry.getValue()) {
                if (idx >= 0 && idx < indexed.subjects().size()) {
                    final String subject = indexed.subjects().get(idx);
                    subjectMap.computeIfAbsent(subject, k -> new ArrayList<>()).add(pointer);
                }
            }
        }

        return subjectMap;
    }

    /**
     * Parses the indexed format of partial access paths.
     * Format: { "subjects": ["subj1", "subj2"], "paths": { "/path1": [0, 1], "/path2": [1] } }
     *
     * @param jsonObject the indexed JSON object
     * @return IndexedPartialAccessPaths model
     */
    static IndexedPartialAccessPaths parseIndexedPartialAccessPaths(final JsonObject jsonObject) {
        final List<String> subjects = jsonObject.getValue(SUBJECTS_KEY)
                .filter(JsonValue::isArray)
                .map(JsonValue::asArray)
                .orElse(JsonFactory.newArray())
                .stream()
                .filter(JsonValue::isString)
                .map(JsonValue::asString)
                .toList();

        final JsonObject pathsObject = jsonObject.getValue(PATHS_KEY)
                .filter(JsonValue::isObject)
                .map(JsonValue::asObject)
                .orElse(JsonFactory.newObject());

        final Map<JsonPointer, List<Integer>> paths = new LinkedHashMap<>();
        extractPathsRecursively(pathsObject, JsonPointer.empty(), paths);

        return new IndexedPartialAccessPaths(subjects, paths);
    }

    /**
     * Recursively extracts paths and indices from a potentially nested JSON object.
     * Handles the case where JsonKey.of("/path") creates nested structure.
     *
     * @param jsonObject the JSON object (may be nested)
     * @param currentPath the current path prefix (for recursion)
     * @param paths the result map to populate
     */
    private static void extractPathsRecursively(
            final JsonObject jsonObject,
            final JsonPointer currentPath,
            final Map<JsonPointer, List<Integer>> paths) {

        for (final JsonField field : jsonObject) {
            final String keyString = field.getKey().toString();
            if (keyString.isEmpty()) {
                if (field.getValue().isObject()) {
                    extractPathsRecursively(field.getValue().asObject(), currentPath, paths);
                }
                continue;
            }
            
            final JsonPointer fieldPath = currentPath.isEmpty()
                    ? JsonPointer.of(keyString)
                    : currentPath.append(JsonPointer.of(keyString));
            final JsonValue value = field.getValue();

            if (value.isArray()) {
                final List<Integer> indexes = value.asArray()
                        .stream()
                        .filter(JsonValue::isNumber)
                        .map(JsonValue::asInt)
                        .toList();
                if (!indexes.isEmpty()) {
                    paths.put(fieldPath, indexes);
                }
            } else if (value.isObject()) {
                extractPathsRecursively(value.asObject(), fieldPath, paths);
            }
        }
    }

    /**
     * Filters a JSON object to only include paths that are explicitly in {@code accessiblePaths}
     * or are parents of paths in {@code accessiblePaths}.
     *
     * @param jsonObject the JSON object to filter
     * @param accessiblePaths the set of accessible JsonPointer paths
     * @return filtered JSON object
     */
    public static JsonObject filterJsonByPaths(final JsonObject jsonObject,
            final Set<JsonPointer> accessiblePaths) {

        if (accessiblePaths.contains(ROOT_PATH)) {
            return jsonObject;
        }

        if (accessiblePaths.isEmpty()) {
            return JsonFactory.newObject();
        }

        final PathTrie pathTrie = PathTrie.fromPaths(accessiblePaths);

        final JsonObject filteredRoot = filterJsonRecursive(jsonObject, ROOT_PATH, pathTrie);

        if (filteredRoot.isEmpty()) {
            return JsonFactory.newObject();
        }

        return filteredRoot;
    }

    /**
     * Removes the given paths from a JSON object. A path in {@code keptPaths} is kept even if it is removed or lies
     * below a removed path. Objects which become empty by a removal are removed as well, objects which were empty
     * before are kept. A path below an array is removed from every JSON object in the array; the objects remain in the
     * array, also if they become empty.
     *
     * @param jsonObject the JSON object to remove the paths from.
     * @param removedPaths the paths to remove, relative to {@code jsonObject}; the empty path removes everything.
     * @param keptPaths top-level paths which are never removed.
     * @return the JSON object without the removed paths, the same instance if nothing was removed.
     */
    public static JsonObject removePaths(final JsonObject jsonObject,
            final Set<JsonPointer> removedPaths,
            final Set<JsonPointer> keptPaths) {

        if (removedPaths.isEmpty()) {
            return jsonObject;
        }
        if (removedPaths.contains(ROOT_PATH)) {
            return keptPaths.isEmpty() ? JsonFactory.newObject() : filterJsonByPaths(jsonObject, keptPaths);
        }
        JsonObject result = jsonObject;
        for (final JsonPointer removedPath : removedPaths) {
            if (!keptPaths.contains(removedPath)) {
                result = removePathPruningEmptiedParents(result, removedPath);
            }
        }
        return result;
    }

    /**
     * Removes the given paths from every JSON object in an array, also in nested arrays.
     *
     * @param jsonArray the array.
     * @param removedPaths the paths to remove, relative to the objects in the array; must not contain the empty path.
     * @return the array without the removed paths, the same instance if nothing was removed.
     */
    public static JsonArray removePathsFromArrayElements(final JsonArray jsonArray,
            final Set<JsonPointer> removedPaths) {

        JsonArray result = jsonArray;
        for (final JsonPointer removedPath : removedPaths) {
            result = removePathFromArrayElements(result, removedPath);
        }
        return result;
    }

    private static JsonArray removePathFromArrayElements(final JsonArray jsonArray, final JsonPointer path) {
        boolean changed = false;
        final JsonArrayBuilder builder = JsonFactory.newArrayBuilder();
        for (final JsonValue element : jsonArray) {
            final JsonValue filteredElement;
            if (element.isArray()) {
                filteredElement = removePathFromArrayElements(element.asArray(), path);
            } else if (element.isObject() && !element.isNull()) {
                filteredElement = removePathPruningEmptiedParents(element.asObject(), path);
            } else {
                filteredElement = element;
            }
            changed |= filteredElement != element;
            builder.add(filteredElement);
        }
        return changed ? builder.build() : jsonArray;
    }

    private static JsonObject removePathPruningEmptiedParents(final JsonObject jsonObject, final JsonPointer path) {
        final JsonKey key = path.getRoot().orElseThrow();
        final Optional<JsonValue> child = jsonObject.getValue(key);
        if (child.isEmpty()) {
            return jsonObject;
        }
        if (path.getLevelCount() == 1) {
            return jsonObject.remove(key);
        }
        final JsonValue childValue = child.get();
        if (childValue.isArray()) {
            final JsonArray childArray = childValue.asArray();
            final JsonArray filteredArray = removePathFromArrayElements(childArray, path.nextLevel());
            return filteredArray == childArray ? jsonObject : jsonObject.setValue(key, filteredArray);
        }
        if (!childValue.isObject() || childValue.isNull()) {
            return jsonObject;
        }
        final JsonObject childObject = childValue.asObject();
        final JsonObject filteredChild = removePathPruningEmptiedParents(childObject, path.nextLevel());
        if (filteredChild == childObject) {
            return jsonObject;
        }
        return filteredChild.isEmpty() ? jsonObject.remove(key) : jsonObject.setValue(key, filteredChild);
    }

    /**
     * Recursively filters a JSON object based on accessible paths.
     * Uses a PathTrie for efficient prefix matching.
     * <p>
     * A field is included when any of the following holds:
     * <ul>
     *   <li>The field path is an exact match in the accessible set.</li>
     *   <li>The field has an accessible descendant (partial match — recurse) in a JSON object, also in JSON objects
     *       in an array. Other values (strings, numbers, booleans, {@code null}) cannot be partially accessible and
     *       are not included.</li>
     *   <li>A proper ancestor of the field path is an exact match — in which case the entire
     *       subtree rooted at this field is included as-is (no further filtering needed). This
     *       mirrors Ditto policy semantics: a READ grant on an ancestor grants read on every
     *       descendant.</li>
     * </ul>
     *
     * @param jsonObject the JSON object to filter
     * @param currentPath the current path in the JSON structure
     * @param pathTrie the PathTrie for efficient path matching
     * @return filtered JSON object
     */
    private static JsonObject filterJsonRecursive(final JsonObject jsonObject,
            final JsonPointer currentPath,
            final PathTrie pathTrie) {

        final JsonObjectBuilder builder = JsonFactory.newObjectBuilder();

        for (final JsonField field : jsonObject) {
            final JsonPointer fieldPath = currentPath.isEmpty()
                    ? JsonPointer.of("/" + field.getKey())
                    : currentPath.append(JsonPointer.of("/" + field.getKey()));

            final boolean hasAncestorMatch = pathTrie.hasAncestorMatch(fieldPath);
            final boolean isExactMatch = pathTrie.isExactMatch(fieldPath);

            if (hasAncestorMatch || isExactMatch) {
                // Ancestor or exact match: the entire subtree (or scalar) is accessible.
                // Include the field as-is; no need to descend further because every descendant
                // is implicitly granted by the ancestor/exact grant.
                builder.set(field);
            } else if (pathTrie.hasAccessibleDescendant(fieldPath)) {
                // Partial match: some descendants are accessible, recurse to filter them.
                final JsonValue filteredValue = filterValueBelowAccessibleDescendants(field.getValue(), fieldPath,
                        pathTrie);
                if (filteredValue != null) {
                    builder.set(field.getKey(), filteredValue);
                }
            }
        }

        return builder.build();
    }

    /**
     * Filters a value of which only descendants are accessible: the accessible fields of a JSON object, or of the
     * JSON objects in an array. Other values cannot be accessed partially.
     *
     * @return the filtered value, or {@code null} if nothing of it is accessible.
     */
    @Nullable
    private static JsonValue filterValueBelowAccessibleDescendants(final JsonValue value, final JsonPointer path,
            final PathTrie pathTrie) {

        if (value.isObject() && !value.isNull()) {
            final JsonObject filteredObject = filterJsonRecursive(value.asObject(), path, pathTrie);
            return filteredObject.isEmpty() ? null : filteredObject;
        }
        if (value.isArray()) {
            final JsonArray filteredArray = value.asArray().stream()
                    .map(element -> filterValueBelowAccessibleDescendants(element, path, pathTrie))
                    .filter(Objects::nonNull)
                    .collect(JsonCollectors.valuesToArray());
            return filteredArray.isEmpty() ? null : filteredArray;
        }
        return null;
    }
}

