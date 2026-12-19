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

import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import org.apache.pekko.actor.AbstractActorWithTimers;
import org.apache.pekko.actor.Props;
import org.apache.pekko.pattern.Patterns;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoDiagnosticLoggingAdapter;
import org.eclipse.ditto.internal.utils.pekko.logging.DittoLoggerFactory;
import org.eclipse.ditto.timeseries.api.TimeseriesAdapter;

/**
 * Cluster singleton calling {@link TimeseriesAdapter#deleteExpired()} at the adapter's
 * {@link TimeseriesAdapter#getExpiryInterval() expiry interval}, so that one instance of the cluster deletes. The
 * first deletion runs shortly after start, so that restarts and singleton handovers do not postpone it. A failed one
 * is retried with {@link TimeseriesAdapter#retryFailedDeletions()} after that same delay, doubled after each failure
 * in a row up to the interval. A tick arriving while a deletion still runs is skipped.
 */
final class TimeseriesExpiryActor extends AbstractActorWithTimers {

    static final String ACTOR_NAME = "timeseriesExpiry";

    private static final Duration FIRST_DELAY = Duration.ofMinutes(1);

    private final DittoDiagnosticLoggingAdapter log = DittoLoggerFactory.getDiagnosticLoggingAdapter(this);
    private final TimeseriesAdapter adapter;
    private final Duration firstDelay;
    private final Duration interval;
    private Duration retryDelay;
    private boolean running;

    @SuppressWarnings("unused")
    private TimeseriesExpiryActor(final TimeseriesAdapter adapter, final Duration firstDelay,
            final Duration interval) {

        this.adapter = adapter;
        this.firstDelay = firstDelay;
        this.interval = interval;
        retryDelay = firstDelay;
    }

    static Props props(final TimeseriesAdapter adapter, final Duration interval) {
        return props(adapter, FIRST_DELAY.compareTo(interval) < 0 ? FIRST_DELAY : interval, interval);
    }

    static Props props(final TimeseriesAdapter adapter, final Duration firstDelay, final Duration interval) {
        return Props.create(TimeseriesExpiryActor.class, adapter, firstDelay, interval);
    }

    @Override
    public void preStart() {
        getTimers().startTimerWithFixedDelay(Control.TICK, Control.TICK, firstDelay, interval);
    }

    @Override
    public Receive createReceive() {
        return receiveBuilder()
                .matchEquals(Control.TICK, tick -> start(adapter::deleteExpired))
                .matchEquals(Control.RETRY, retry -> start(adapter::retryFailedDeletions))
                .match(Deleted.class, this::deleted)
                .build();
    }

    private void start(final Supplier<CompletionStage<Void>> deletion) {
        if (running) {
            log.warning("Deletion of expired timeseries points started earlier is still running; skipping this one.");
            return;
        }
        running = true;
        Patterns.pipe(deletion.get().handle((ignored, error) -> new Deleted(error)),
                getContext().getDispatcher()).to(getSelf());
    }

    private void deleted(final Deleted deleted) {
        running = false;
        if (deleted.error == null) {
            getTimers().cancel(Control.RETRY);
            retryDelay = firstDelay;
            return;
        }
        log.warning("Deleting expired timeseries points failed; retrying in <{}>: {}", retryDelay, deleted.error);
        getTimers().startSingleTimer(Control.RETRY, Control.RETRY, retryDelay);
        final Duration doubled = retryDelay.multipliedBy(2);
        retryDelay = doubled.compareTo(interval) < 0 ? doubled : interval;
    }

    private enum Control {
        TICK,
        RETRY
    }

    private record Deleted(@Nullable Throwable error) {}

}
