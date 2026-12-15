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

package org.eclipse.ditto.connectivity.service.messaging.monitoring.logs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.connectivity.model.ConnectionId;
import org.eclipse.ditto.connectivity.model.ConnectivityModelFactory;
import org.eclipse.ditto.connectivity.model.LogCategory;
import org.eclipse.ditto.connectivity.model.LogEntry;
import org.eclipse.ditto.connectivity.model.LogLevel;
import org.eclipse.ditto.connectivity.model.LogType;
import org.eclipse.ditto.connectivity.service.messaging.monitoring.ConnectionMonitor;
import org.junit.Test;
import org.komamitsu.fluency.BufferFullException;
import org.komamitsu.fluency.EventTime;
import org.komamitsu.fluency.Fluency;
import org.mockito.ArgumentCaptor;

/**
 * Unit test for {@link FluentPublishingConnectionLogger}.
 */
public final class FluentPublishingConnectionLoggerTest {

    @Test
    public void closeDoesNotCloseSharedFluencyForwarder() throws IOException {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildLogger(fluency);

        underTest.close();

        verifyNoInteractions(fluency);
    }

    @Test
    public void loggerStillEmitsAfterCloseIsCalledOnSibling() throws IOException {
        final Fluency fluency = mock(Fluency.class);

        // Simulate two loggers sharing the same Fluency (as in production)
        final FluentPublishingConnectionLogger loggerA = buildLogger(fluency);
        final FluentPublishingConnectionLogger loggerB = buildLogger(fluency);

        // Close logger A (e.g., connection invalidated)
        loggerA.close();

        // Logger B should still be able to emit
        final ConnectionMonitor.InfoProvider info = mock(ConnectionMonitor.InfoProvider.class);
        when(info.getCorrelationId()).thenReturn("test-correlation");
        when(info.getTimestamp()).thenReturn(Instant.now());

        loggerB.success(info, "test message after sibling close");

        verify(fluency).emit(anyString(), any(), anyMap());
    }

    @Test
    public void unpublishedLogLevelIsNeitherFormattedNorEmitted() {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);
        final ConnectionMonitor.InfoProvider info = mock(ConnectionMonitor.InfoProvider.class);

        underTest.success(info, "success of {0}", "message");

        verifyNoInteractions(info, fluency);
    }

    @Test
    public void publishedLogLevelIsEmittedWithFormattedMessage() throws IOException {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);
        final ConnectionMonitor.InfoProvider info =
                InfoProviderFactory.forHeaders(Map.of("correlation-id", "test-correlation", "foo", "bar"));

        underTest.failure(info, "failure of {0}", "message");

        final Map<String, Object> emitted = captureEmitted(fluency);
        assertThat(emitted)
                .containsEntry("level", LogLevel.FAILURE.getLevel())
                .containsEntry("correlationId", "test-correlation");
        assertThat((String) emitted.get("message"))
                .startsWith("failure of message")
                .contains(" - Message headers: ")
                .contains("foo=bar");
    }

    @Test
    public void unpublishedFailureDoesNotUseTheException() {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildSuccessOnlyLogger(fluency);
        final ConnectionMonitor.InfoProvider info = mock(ConnectionMonitor.InfoProvider.class);
        final DittoRuntimeException dittoRuntimeException = mock(DittoRuntimeException.class);

        underTest.failure(info, dittoRuntimeException);
        underTest.failure(info, "failure of {0}", "message");

        verifyNoInteractions(info, fluency, dittoRuntimeException);
    }

    @Test
    public void unpublishedExceptionIsNeitherFormattedNorEmitted() {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildSuccessOnlyLogger(fluency);
        final ConnectionMonitor.InfoProvider info = mock(ConnectionMonitor.InfoProvider.class);
        final Throwable exception = mock(Throwable.class);

        underTest.exception(info, exception);
        underTest.exception(info, "exception of {0}", "message");

        verifyNoInteractions(info, fluency, exception);
    }

    @Test
    public void exceptionIsEmittedAsFailure() throws IOException {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);

        underTest.exception(InfoProviderFactory.empty(), new IllegalStateException("boom"));

        final Map<String, Object> emitted = captureEmitted(fluency);
        assertThat(emitted).containsEntry("level", LogLevel.FAILURE.getLevel());
        assertThat((String) emitted.get("message")).contains("boom");
    }

    @Test
    public void logEntryIsOnlyEmittedForPublishedLogLevel() throws IOException {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);

        underTest.logEntry(newLogEntry(LogLevel.SUCCESS, "success entry"));
        verifyNoInteractions(fluency);

        underTest.logEntry(newLogEntry(LogLevel.FAILURE, "failure entry"));
        assertThat(captureEmitted(fluency)).containsEntry("message", "failure entry");
    }

    @Test
    public void emitFailureIsNotPropagated() throws IOException {
        final Fluency fluency = mock(Fluency.class);
        doThrow(new BufferFullException("buffer full"))
                .doThrow(new IllegalStateException("unexpected"))
                .when(fluency).emit(anyString(), any(EventTime.class), anyMap());
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);

        assertThatCode(() -> {
            underTest.failure(InfoProviderFactory.empty(), "failure of {0}", "message");
            underTest.logEntry(newLogEntry(LogLevel.FAILURE, "failure entry"));
        }).doesNotThrowAnyException();
        verify(fluency, times(2)).emit(anyString(), any(EventTime.class), anyMap());
    }

    @Test
    public void formattingFailureIsNotPropagated() {
        final Fluency fluency = mock(Fluency.class);
        final FluentPublishingConnectionLogger underTest = buildFailureOnlyLogger(fluency);
        final ConnectionMonitor.InfoProvider info = mock(ConnectionMonitor.InfoProvider.class);
        when(info.getHeaders()).thenThrow(new IllegalStateException("unexpected"));

        assertThatCode(() -> underTest.failure(info, "failure of {0}", "message")).doesNotThrowAnyException();
        verifyNoInteractions(fluency);
    }

    @Test
    public void failureLogLimiterLogsFirstFailureAndThenAtMostOncePerInterval() {
        final long start = 1_000L;
        final long interval = Duration.ofSeconds(10).toNanos();
        final FluentPublishingConnectionLogger.FailureLogLimiter underTest =
                new FluentPublishingConnectionLogger.FailureLogLimiter(Duration.ofSeconds(10), start);

        assertThat(underTest.tryAcquire(start)).isZero();
        assertThat(underTest.tryAcquire(start + 1)).isEqualTo(-1);
        assertThat(underTest.tryAcquire(start + interval - 1)).isEqualTo(-1);
        assertThat(underTest.tryAcquire(start + interval)).isEqualTo(2);
        assertThat(underTest.tryAcquire(start + interval + 1)).isEqualTo(-1);
        assertThat(underTest.tryAcquire(start + 3 * interval)).isEqualTo(1);
    }

    @Test
    public void failureLogLimiterHandlesNanoTimeOverflow() {
        final long start = Long.MAX_VALUE - 5;
        final FluentPublishingConnectionLogger.FailureLogLimiter underTest =
                new FluentPublishingConnectionLogger.FailureLogLimiter(Duration.ofSeconds(10), start);

        assertThat(underTest.tryAcquire(start)).isZero();
        assertThat(underTest.tryAcquire(start + 10)).isEqualTo(-1);
        assertThat(underTest.tryAcquire(start + Duration.ofSeconds(10).toNanos())).isEqualTo(1);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> captureEmitted(final Fluency fluency) throws IOException {
        final ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(fluency).emit(anyString(), any(EventTime.class), captor.capture());
        return captor.getValue();
    }

    private static LogEntry newLogEntry(final LogLevel logLevel, final String message) {
        return ConnectivityModelFactory.newLogEntryBuilder("test-correlation", Instant.now(), LogCategory.CONNECTION,
                LogType.OTHER, logLevel, message).build();
    }

    private static FluentPublishingConnectionLogger buildSuccessOnlyLogger(final Fluency fluency) {
        return FluentPublishingConnectionLogger
                .newBuilder(ConnectionId.of("test-connection"), LogCategory.CONNECTION, LogType.OTHER,
                        fluency, Duration.ofSeconds(5))
                .withLogLevels(List.of(LogLevel.SUCCESS))
                .logHeadersAndPayload()
                .build();
    }

    private static FluentPublishingConnectionLogger buildFailureOnlyLogger(final Fluency fluency) {
        return FluentPublishingConnectionLogger
                .newBuilder(ConnectionId.of("test-connection"), LogCategory.CONNECTION, LogType.OTHER,
                        fluency, Duration.ofSeconds(5))
                .withLogLevels(List.of(LogLevel.FAILURE))
                .logHeadersAndPayload()
                .build();
    }

    private static FluentPublishingConnectionLogger buildLogger(final Fluency fluency) {
        return FluentPublishingConnectionLogger
                .newBuilder(ConnectionId.of("test-connection"), LogCategory.CONNECTION, LogType.OTHER,
                        fluency, Duration.ofSeconds(5))
                .withLogLevels(List.of(LogLevel.SUCCESS, LogLevel.FAILURE))
                .build();
    }
}
