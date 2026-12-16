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

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.annotation.Nullable;

import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;

/**
 * A parsed {@code ditto-partial-access-paths} or {@code ditto-revoked-access-paths} header in the indexed format
 * {@code {"subjects":[...],"paths":{"attributes/secret":[0]},"root":[0]}}; {@code root} is optional and only used
 * by the revoked header. A header which cannot be parsed completely is {@link #getMalformedReason() malformed}, which
 * callers must treat as "nothing readable".
 * <p>
 * Instances are immutable and shared: {@link #parse(String)} keeps up to {@value #CACHE_SIZE} recently parsed headers
 * of at most {@value #MAX_CACHED_HEADER_LENGTH} characters in a cache, as the same header value is parsed for every
 * subscriber of a signal and repeats for the signals of things with the same policy.
 */
final class AccessPathsHeader {

    static final AccessPathsHeader ABSENT = new AccessPathsHeader(Map.of(), Set.of(), null);

    /**
     * Longer header values are parsed but not cached, which bounds the memory the cache retains for the lifetime of
     * the JVM to {@value #CACHE_SIZE} such headers plus their parsed paths.
     */
    static final int MAX_CACHED_HEADER_LENGTH = 32 * 1024;

    private static final String SUBJECTS_KEY = "subjects";
    private static final String ROOT_KEY = "root";

    /*
     * Lossy, 2-way set-associative cache of parsed headers: the slots of a set are adjacent, a new header is put into
     * the first slot and moves the previous one into the second slot, evicting that. Two ways keep the partial and
     * the revoked header of a signal cached even if their hashes fall into the same set. It never blocks; racing
     * threads may parse the same header twice or lose an entry, which is harmless as entries are immutable.
     */
    private static final int CACHE_SIZE = 256;
    private static final CachedHeader[] CACHE = new CachedHeader[CACHE_SIZE];

    private final Map<String, List<JsonPointer>> pathsBySubject;
    private final Set<String> rootSubjects;
    @Nullable private final String malformedReason;

    private AccessPathsHeader(final Map<String, List<JsonPointer>> pathsBySubject, final Set<String> rootSubjects,
            @Nullable final String malformedReason) {
        this.pathsBySubject = pathsBySubject;
        this.rootSubjects = rootSubjects;
        this.malformedReason = malformedReason;
    }

    static AccessPathsHeader parse(@Nullable final String headerValue) {
        if (headerValue == null || headerValue.isEmpty()) {
            return ABSENT;
        }
        if (headerValue.length() > MAX_CACHED_HEADER_LENGTH) {
            return parseUncached(headerValue);
        }
        final int hash = headerValue.hashCode();
        final int set = (hash ^ (hash >>> 16)) & (CACHE_SIZE - 2);
        final CachedHeader first = CACHE[set];
        if (first != null && first.matches(hash, headerValue)) {
            return first.header();
        }
        final CachedHeader second = CACHE[set + 1];
        if (second != null && second.matches(hash, headerValue)) {
            return second.header();
        }
        final AccessPathsHeader header = parseUncached(headerValue);
        if (first != null) {
            CACHE[set + 1] = first;
        }
        CACHE[set] = new CachedHeader(hash, headerValue, header);
        return header;
    }

    private static AccessPathsHeader parseUncached(final String headerValue) {
        try {
            final JsonValue json = JsonFactory.readFrom(headerValue);
            if (!json.isObject() || json.isNull()) {
                return malformed("not a JSON object");
            }
            final JsonObject jsonObject = json.asObject();
            final JsonValue subjectsValue = jsonObject.getValue(SUBJECTS_KEY).orElse(null);
            if (subjectsValue == null || !subjectsValue.isArray() ||
                    !subjectsValue.asArray().stream().allMatch(JsonValue::isString)) {
                return malformed("no subjects array");
            }
            final IndexedPartialAccessPaths indexed = JsonPartialAccessFilter.parseIndexedPartialAccessPaths(
                    jsonObject);
            final int subjectCount = indexed.subjects().size();
            final boolean invalidIndex = indexed.paths().values().stream()
                    .flatMap(List::stream)
                    .anyMatch(index -> index < 0 || index >= subjectCount);
            if (invalidIndex) {
                return malformed("subject index out of range");
            }
            final Set<String> rootSubjects = new HashSet<>();
            final JsonValue rootValue = jsonObject.getValue(ROOT_KEY).orElse(null);
            if (rootValue != null) {
                if (!rootValue.isArray()) {
                    return malformed("root is no array");
                }
                for (final JsonValue index : rootValue.asArray()) {
                    if (!index.isInt() || index.asInt() < 0 || index.asInt() >= subjectCount) {
                        return malformed("root subject index out of range");
                    }
                    rootSubjects.add(indexed.subjects().get(index.asInt()));
                }
            }
            return new AccessPathsHeader(readOnly(JsonPartialAccessFilter.expandIndexed(indexed)),
                    Collections.unmodifiableSet(rootSubjects), null);
        } catch (final RuntimeException e) {
            return malformed(String.valueOf(e.getMessage()));
        }
    }

    /*
     * Wraps instead of copying: expandIndexed returns a new map of new lists which nothing else references.
     */
    private static Map<String, List<JsonPointer>> readOnly(final Map<String, List<JsonPointer>> pathsBySubject) {
        if (pathsBySubject.isEmpty()) {
            return Map.of();
        }
        pathsBySubject.replaceAll((subject, paths) -> Collections.unmodifiableList(paths));
        return Collections.unmodifiableMap(pathsBySubject);
    }

    private static AccessPathsHeader malformed(final String reason) {
        return new AccessPathsHeader(Map.of(), Set.of(), reason);
    }

    Map<String, List<JsonPointer>> getPathsBySubject() {
        return pathsBySubject;
    }

    Set<String> getRootSubjects() {
        return rootSubjects;
    }

    /**
     * @return why the header is malformed, empty if it is not.
     */
    Optional<String> getMalformedReason() {
        return Optional.ofNullable(malformedReason);
    }

    private record CachedHeader(int hash, String headerValue, AccessPathsHeader header) {

        boolean matches(final int otherHash, final String otherHeaderValue) {
            return hash == otherHash && headerValue.equals(otherHeaderValue);
        }
    }

}
