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
package org.eclipse.ditto.policies.enforcement;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.ditto.internal.utils.cache.Cache;
import org.eclipse.ditto.internal.utils.cache.CacheFactory;
import org.eclipse.ditto.internal.utils.cache.config.CacheConfig;
import org.eclipse.ditto.internal.utils.cache.entry.Entry;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoLoggerFactory;
import org.eclipse.ditto.internal.utils.pekko.logging.ThreadSafeDittoLogger;
import org.eclipse.ditto.policies.enforcement.config.NamespacePoliciesConfig;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;

import com.github.benmanes.caffeine.cache.AsyncCacheLoader;

import scala.concurrent.ExecutionContextExecutor;

final class PolicyEnforcerCache implements Cache<PolicyId, Entry<PolicyEnforcer>> {

    private static final ThreadSafeDittoLogger LOGGER =
            DittoLoggerFactory.getThreadSafeLogger(PolicyEnforcerCache.class);

    private final Cache<PolicyId, Entry<PolicyEnforcer>> delegate;
    // Reverse index: importedPolicyId -> set of policies that import it.
    // Used to cascade invalidation from imported policies to their importers.
    private final Map<PolicyId, Set<PolicyId>> policyIdToImportingMap;
    // Forward index: importingPolicyId -> set of policies it imports.
    // Lets deregisterImportMappings run in O(k) (k = imports of this policy) instead of O(N) over the full reverse map.
    private final Map<PolicyId, Set<PolicyId>> importingPolicyIdToImportedMap;
    private final NamespacePoliciesConfig namespacePoliciesConfig;

    PolicyEnforcerCache(final AsyncCacheLoader<PolicyId, Entry<PolicyEnforcer>> policyEnforcerCacheLoader,
            final ExecutionContextExecutor cacheDispatcher,
            final CacheConfig cacheConfig,
            final NamespacePoliciesConfig namespacePoliciesConfig) {
        policyIdToImportingMap = new ConcurrentHashMap<>();
        importingPolicyIdToImportedMap = new ConcurrentHashMap<>();
        this.namespacePoliciesConfig = namespacePoliciesConfig;
        if (!(policyEnforcerCacheLoader instanceof PolicyEnforcerCacheLoader)) {
            LOGGER.warn("Policy enforcer cache loader <{}> does not report the policies loaded during import " +
                    "resolution - changes of policies imported via transitiveImports chains deeper than one level " +
                    "will not invalidate cached enforcers.", policyEnforcerCacheLoader.getClass().getName());
        }
        this.delegate = CacheFactory.createCache(
                (policyId, executor) -> loadWithResolvedPolicyIds(policyEnforcerCacheLoader, policyId, executor)
                        .thenApplyAsync(loadedPolicyEnforcer -> {
                                    // Register import mappings eagerly (before the cache entry becomes
                                    // visible to readers) to avoid a window where the entry is cached
                                    // but invalidation of an imported policy cannot cascade to it.
                                    final Entry<PolicyEnforcer> policyEnforcerEntry = loadedPolicyEnforcer.entry();
                                    if (policyEnforcerEntry != null) {
                                        policyEnforcerEntry.get()
                                                .flatMap(PolicyEnforcer::getPolicy)
                                                .ifPresent(policy -> registerImportMappings(policyId, policy,
                                                        loadedPolicyEnforcer.resolvedPolicyIds()));
                                    }
                                    return policyEnforcerEntry;
                                },
                                cacheDispatcher
                        ),
                cacheConfig,
                "policy_enforcer_cache",
                cacheDispatcher
        );
    }

    private static CompletableFuture<PolicyEnforcerCacheLoader.LoadedPolicyEnforcer> loadWithResolvedPolicyIds(
            final AsyncCacheLoader<PolicyId, Entry<PolicyEnforcer>> policyEnforcerCacheLoader,
            final PolicyId policyId,
            final Executor executor) throws Exception {

        if (policyEnforcerCacheLoader instanceof PolicyEnforcerCacheLoader loader) {
            return loader.asyncLoadWithResolvedPolicyIds(policyId, executor);
        }
        // other loaders (only used in tests) don't report the policies loaded during import resolution: only the
        // declared imports and transitiveImports of the loaded policy are registered then
        return policyEnforcerCacheLoader.asyncLoad(policyId, executor)
                .thenApply(entry -> new PolicyEnforcerCacheLoader.LoadedPolicyEnforcer(entry, Set.of()));
    }

    /**
     * Registers the loaded policy as importer of all policies its enforcer depends on, replacing earlier
     * registrations: its direct imports, the {@code transitiveImports} declared on them and all other policies
     * loaded while resolving its imports - e.g. D for the chain A -> B -> C -> D, which A depends on via the
     * {@code transitiveImports} declared by B.
     * The namespace root policies applied to the policy (and the policies they import) are not registered: the root
     * policies are cached themselves, and their invalidation invalidates their namespace dependents.
     */
    private void registerImportMappings(final PolicyId policyId, final Policy policy,
            final Set<PolicyId> resolvedPolicyIds) {

        deregisterImportMappings(policyId);
        policy.getPolicyImports().stream().forEach(policyImport -> {
            registerImportMapping(policyImport.getImportedPolicyId(), policyId);
            policyImport.getTransitiveImports()
                    .forEach(transitivePolicyId -> registerImportMapping(transitivePolicyId, policyId));
        });
        resolvedPolicyIds.stream()
                .filter(resolvedPolicyId -> !resolvedPolicyId.equals(policyId))
                .forEach(resolvedPolicyId -> registerImportMapping(resolvedPolicyId, policyId));
    }

    /**
     * Removes {@code importingPolicyId} from all value sets in the import mapping.
     * Called before re-registering mappings on policy reload so that stale entries
     * (e.g. from removed imports or transitive imports) don't accumulate.
     */
    private void deregisterImportMappings(final PolicyId importingPolicyId) {
        final Set<PolicyId> previouslyImported = importingPolicyIdToImportedMap.remove(importingPolicyId);
        if (previouslyImported == null) {
            return;
        }
        for (final PolicyId importedPolicyId : previouslyImported) {
            policyIdToImportingMap.computeIfPresent(importedPolicyId, (id, set) -> {
                set.remove(importingPolicyId);
                return set.isEmpty() ? null : set;
            });
        }
    }

    private void registerImportMapping(final PolicyId importedPolicyId, final PolicyId importingPolicyId) {
        policyIdToImportingMap.compute(importedPolicyId, (id, importingPolicyIds) -> {
            final Set<PolicyId> newImportingPolicyIds =
                    importingPolicyIds == null ? new HashSet<>() : importingPolicyIds;
            newImportingPolicyIds.add(importingPolicyId);
            return newImportingPolicyIds;
        });
        importingPolicyIdToImportedMap.compute(importingPolicyId, (id, importedPolicyIds) -> {
            final Set<PolicyId> newImportedPolicyIds =
                    importedPolicyIds == null ? new HashSet<>() : importedPolicyIds;
            newImportedPolicyIds.add(importedPolicyId);
            return newImportedPolicyIds;
        });
    }

    @Override
    public CompletableFuture<Optional<Entry<PolicyEnforcer>>> get(final PolicyId key) {
        return delegate.get(key);
    }

    @Override
    public CompletableFuture<Optional<Entry<PolicyEnforcer>>> get(final PolicyId key,
            final Function<Throwable, Optional<Entry<PolicyEnforcer>>> errorHandler) {
        return delegate.get(key, errorHandler);
    }

    @Override
    public CompletableFuture<Optional<Entry<PolicyEnforcer>>> getIfPresent(final PolicyId key) {
        return delegate.getIfPresent(key);
    }

    @Override
    public Optional<Entry<PolicyEnforcer>> getBlocking(final PolicyId key) {
        return delegate.getBlocking(key);
    }

    @Override
    public boolean invalidate(final PolicyId policyId) {
        // Invalidate the changed policy itself
        final boolean directlyCached = delegate.invalidate(policyId);

        // Invalidate all policies whose enforcer depends on the changed policy - which import it directly, via
        // transitiveImports or in a deeper transitiveImports chain (see registerImportMappings) - and for each such
        // importer that is itself a namespace root, also invalidate its namespace dependents.
        // This covers the transitive case: imported-policy changes → root-policy (importer) is
        // invalidated → child policies in matching namespaces are also invalidated.
        final Set<PolicyId> importingPolicies =
                Optional.ofNullable(policyIdToImportingMap.remove(policyId)).orElseGet(Set::of);
        final boolean indirectlyCachedViaImport = importingPolicies.stream()
                .map(importingPolicyId -> {
                    final boolean importerInvalidated = delegate.invalidate(importingPolicyId);
                    final boolean namespaceDependentsInvalidated =
                            invalidateNamespaceDependents(importingPolicyId, delegate::invalidate);
                    return importerInvalidated || namespaceDependentsInvalidated;
                })
                .reduce((previous, next) -> previous || next)
                .orElse(false);

        // Invalidate all cached policies in namespaces that use the changed policy as a namespace root
        final boolean indirectlyCachedViaNamespaceRoot = invalidateNamespaceDependents(policyId,
                delegate::invalidate);

        return directlyCached || indirectlyCachedViaImport || indirectlyCachedViaNamespaceRoot;
    }

    @Override
    public boolean invalidateConditionally(final PolicyId policyId,
            final Predicate<Entry<PolicyEnforcer>> valueCondition) {
        // Invalidate the changed policy itself
        final boolean directlyCached = delegate.invalidateConditionally(policyId, valueCondition);

        // Only remove the reverse-mapping when the primary cache entry was actually invalidated.
        // Otherwise importers that remain cached would lose their cascade-invalidation link.
        final Set<PolicyId> importingPolicies;
        if (directlyCached) {
            importingPolicies = Optional.ofNullable(policyIdToImportingMap.remove(policyId)).orElseGet(Set::of);
        } else {
            importingPolicies = Optional.ofNullable(policyIdToImportingMap.get(policyId)).orElseGet(Set::of);
        }
        final boolean indirectlyCachedViaImport = importingPolicies.stream()
                .map(importingPolicyId -> {
                    final boolean importerInvalidated =
                            delegate.invalidateConditionally(importingPolicyId, valueCondition);
                    final boolean namespaceDependentsInvalidated = invalidateNamespaceDependents(
                            importingPolicyId, p -> delegate.invalidateConditionally(p, valueCondition));
                    return importerInvalidated || namespaceDependentsInvalidated;
                })
                .reduce((previous, next) -> previous || next)
                .orElse(false);

        // Invalidate all cached policies in namespaces that use the changed policy as a namespace root
        final boolean indirectlyCachedViaNamespaceRoot = invalidateNamespaceDependents(policyId,
                p -> delegate.invalidateConditionally(p, valueCondition));

        return directlyCached || indirectlyCachedViaImport || indirectlyCachedViaNamespaceRoot;
    }

    private boolean invalidateNamespaceDependents(final PolicyId policyId,
            final Function<PolicyId, Boolean> invalidateFunction) {
        if (!namespacePoliciesConfig.getAllNamespaceRootPolicyIds().contains(policyId)) {
            return false;
        }

        final Set<String> affectedNamespaces = namespacePoliciesConfig.getNamespacesForRootPolicy(policyId);
        if (affectedNamespaces.isEmpty()) {
            return false;
        }

        // O(n) scan over the full cache — acceptable for typical deployments where namespace root policies
        // change infrequently. For very large caches with frequently-changing root policies, consider
        // tracking namespace membership at cache-load time (reverse map: namespace → cached PolicyIds).
        return delegate.asMap().keySet().stream()
                .filter(cachedPolicyId -> affectedNamespaces.stream()
                        .anyMatch(pattern -> NamespacePoliciesConfig.namespaceMatchesPattern(
                                cachedPolicyId.getNamespace(), pattern)))
                .map(invalidateFunction)
                .reduce((a, b) -> a || b)
                .orElse(false);
    }

    /**
     * Returns the IDs of the cached policies registered as depending on the passed policy, for tests.
     *
     * @param policyId the ID of the imported policy.
     * @return the IDs of the importing policies.
     */
    Set<PolicyId> getImportingPolicyIds(final PolicyId policyId) {
        final Set<PolicyId> importingPolicyIds = policyIdToImportingMap.get(policyId);
        return null == importingPolicyIds ? Set.of() : Set.copyOf(importingPolicyIds);
    }

    @Override
    public void put(final PolicyId key, final Entry<PolicyEnforcer> value) {
        delegate.put(key, value);
    }

    @Override
    public ConcurrentMap<PolicyId, Entry<PolicyEnforcer>> asMap() {
        return delegate.asMap();
    }

}
