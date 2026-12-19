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
package org.eclipse.ditto.timeseries.service.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

public final class TimeseriesExpiryActorTest {

    private static final Duration INTERVAL = Duration.ofMillis(100);

    private static ActorSystem actorSystem;

    @BeforeClass
    public static void setUp() {
        actorSystem = ActorSystem.create("TimeseriesExpiryActorTest");
    }

    @AfterClass
    public static void tearDown() {
        TestKit.shutdownActorSystem(actorSystem);
    }

    @Test
    public void deletesAtEveryInterval() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        when(adapter.deleteExpired()).thenReturn(CompletableFuture.completedFuture(null));

        final ActorRef underTest = actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL));
        try {
            verify(adapter, timeout(5_000).atLeast(3)).deleteExpired();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void keepsRetryingAfterFailures() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        when(adapter.deleteExpired()).thenReturn(down());
        when(adapter.retryFailedDeletions()).thenReturn(down());

        final ActorRef underTest = actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL));
        try {
            verify(adapter, timeout(5_000).atLeast(2)).retryFailedDeletions();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void firstDeletionDoesNotWaitForTheInterval() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        when(adapter.deleteExpired()).thenReturn(CompletableFuture.completedFuture(null));

        final ActorRef underTest =
                actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL, Duration.ofHours(1)));
        try {
            verify(adapter, timeout(5_000)).deleteExpired();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void failedDeletionIsRetriedBeforeTheInterval() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        when(adapter.deleteExpired()).thenReturn(down());
        when(adapter.retryFailedDeletions()).thenReturn(CompletableFuture.completedFuture(null));

        final ActorRef underTest =
                actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL, Duration.ofHours(1)));
        try {
            verify(adapter, timeout(5_000)).retryFailedDeletions();
            verify(adapter, after(INTERVAL.toMillis() * 5).times(1)).retryFailedDeletions();
            verify(adapter, times(1)).deleteExpired();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void retriesOfAPersistentFailureBackOff() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        final List<Long> retries = new CopyOnWriteArrayList<>();
        when(adapter.deleteExpired()).thenReturn(down());
        when(adapter.retryFailedDeletions()).thenAnswer(invocation -> {
            retries.add(System.nanoTime());
            return down();
        });

        final ActorRef underTest =
                actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL, Duration.ofHours(1)));
        try {
            verify(adapter, timeout(10_000).atLeast(3)).retryFailedDeletions();
            assertThat(Duration.ofNanos(retries.get(1) - retries.get(0)))
                    .isGreaterThanOrEqualTo(INTERVAL.multipliedBy(2));
            assertThat(Duration.ofNanos(retries.get(2) - retries.get(1)))
                    .isGreaterThanOrEqualTo(INTERVAL.multipliedBy(4));
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void aSuccessfulRunCancelsThePendingRetry() {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        when(adapter.deleteExpired()).thenReturn(down(), CompletableFuture.completedFuture(null));
        when(adapter.retryFailedDeletions()).thenReturn(CompletableFuture.completedFuture(null));

        final ActorRef underTest =
                actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, Duration.ofSeconds(1), INTERVAL));
        try {
            verify(adapter, timeout(5_000).atLeast(3)).deleteExpired();
            verify(adapter, after(1_500).never()).retryFailedDeletions();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    @Test
    public void skipsTicksWhileADeletionRuns() throws Exception {
        final TimeseriesAdapter adapter = mock(TimeseriesAdapter.class);
        final CompletableFuture<Void> running = new CompletableFuture<>();
        when(adapter.deleteExpired()).thenReturn(running, CompletableFuture.completedFuture(null));

        final ActorRef underTest = actorSystem.actorOf(TimeseriesExpiryActor.props(adapter, INTERVAL));
        try {
            verify(adapter, timeout(5_000)).deleteExpired();
            TimeUnit.MILLISECONDS.sleep(INTERVAL.toMillis() * 5);
            verify(adapter, times(1)).deleteExpired();

            running.complete(null);
            verify(adapter, timeout(5_000).atLeast(2)).deleteExpired();
        } finally {
            actorSystem.stop(underTest);
        }
    }

    private static CompletableFuture<Void> down() {
        return CompletableFuture.failedFuture(new IllegalStateException("down"));
    }

}
