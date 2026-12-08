/*
 * Copyright (c) 2020 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.protocol.mappingstrategies;

import org.eclipse.ditto.base.model.signals.ErrorRegistry;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveAggregatedTimeseries;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveAggregatedTimeseriesResponse;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseries;
import org.eclipse.ditto.timeseries.model.signals.commands.RetrieveTimeseriesResponse;

/**
 * Factory class to get instances of all {@link MappingStrategies}.
 */
public final class MappingStrategiesFactory {

    private MappingStrategiesFactory() {
        throw new AssertionError();
    }

    public static PolicyModifyCommandMappingStrategies getPolicyModifyCommandMappingStrategies() {
        return PolicyModifyCommandMappingStrategies.getInstance();
    }

    public static PolicyQueryCommandMappingStrategies getPolicyQueryCommandMappingStrategies() {
        return PolicyQueryCommandMappingStrategies.getInstance();
    }

    public static PolicyModifyCommandResponseMappingStrategies getPolicyModifyCommandResponseMappingStrategies() {
        return PolicyModifyCommandResponseMappingStrategies.getInstance();
    }

    public static PolicyQueryCommandResponseMappingStrategies getPolicyQueryCommandResponseMappingStrategies() {
        return PolicyQueryCommandResponseMappingStrategies.getInstance();
    }

    public static PolicyAnnouncementMappingStrategies getPolicyAnnouncementMappingStrategies() {
        return PolicyAnnouncementMappingStrategies.getInstance();
    }

    public static PolicyEventMappingStrategies getPolicyEventMappingStrategies() {
        return PolicyEventMappingStrategies.getInstance();
    }

    public static ThingMergeCommandMappingStrategies getThingMergeCommandMappingStrategies() {
        return ThingMergeCommandMappingStrategies.getInstance();
    }

    public static ThingModifyCommandMappingStrategies getThingModifyCommandMappingStrategies() {
        return ThingModifyCommandMappingStrategies.getInstance();
    }

    public static ThingQueryCommandMappingStrategies getThingQueryCommandMappingStrategies() {
        return ThingQueryCommandMappingStrategies.getInstance();
    }

    public static ThingDefinitionMigrateCommandMappingStrategies getThingDefinitionMigrateCommandMappingStrategies() {
        return ThingDefinitionMigrateCommandMappingStrategies.getInstance();
    }
    public static RetrieveThingsCommandMappingStrategies getRetrieveThingsCommandMappingStrategies() {
        return RetrieveThingsCommandMappingStrategies.getInstance();
    }

    public static RetrieveThingsCommandResponseMappingStrategies getRetrieveThingsCommandResponseMappingStrategies() {
        return RetrieveThingsCommandResponseMappingStrategies.getInstance();
    }

    public static ThingModifyCommandResponseMappingStrategies getThingModifyCommandResponseMappingStrategies() {
        return ThingModifyCommandResponseMappingStrategies.getInstance();
    }

    public static ThingMergeCommandResponseMappingStrategies getThingMergeCommandResponseMappingStrategies() {
        return ThingMergeCommandResponseMappingStrategies.getInstance();
    }

    public static ThingDefinitionMigrateCommandResponseMappingStrategies getThingDefinitionMigrateCommandResponseMappingStrategies() {
        return ThingDefinitionMigrateCommandResponseMappingStrategies.getInstance();
    }

    public static ThingQueryCommandResponseMappingStrategies getThingQueryCommandResponseMappingStrategies() {
        return ThingQueryCommandResponseMappingStrategies.getInstance();
    }

    public static ThingSearchCommandMappingStrategies getThingSearchCommandMappingStrategies() {
        return ThingSearchCommandMappingStrategies.getInstance();
    }

    public static ThingEventMappingStrategies getThingEventMappingStrategies() {
        return ThingEventMappingStrategies.getInstance();
    }

    public static ThingMergedEventMappingStrategies getThingMergedEventMappingStrategies() {
        return ThingMergedEventMappingStrategies.getInstance();
    }

    public static ThingDefinitionMigratedEventMappingStrategies getThingDefinitionMigratedEventMappingStrategies() {
        return ThingDefinitionMigratedEventMappingStrategies.getInstance();
    }

    public static SubscriptionEventMappingStrategies getSubscriptionEventMappingStrategies(
            final ErrorRegistry<?> errorRegistry) {
        return SubscriptionEventMappingStrategies.getInstance(errorRegistry);
    }

    public static MessageCommandMappingStrategies getMessageCommandMappingStrategies() {
        return MessageCommandMappingStrategies.getInstance();
    }

    public static MessageCommandResponseMappingStrategies getMessageCommandResponseMappingStrategies() {
        return MessageCommandResponseMappingStrategies.getInstance();
    }

    /**
     * Get the mapping strategies for {@link org.eclipse.ditto.connectivity.model.signals.announcements.ConnectivityAnnouncement}s.
     *
     * @return the strategies.
     * @since 2.1.0
     */
    public static ConnectivityAnnouncementMappingStrategies getConnectivityAnnouncementMappingStrategies() {
        return ConnectivityAnnouncementMappingStrategies.getInstance();
    }

    public static StreamingSubscriptionCommandMappingStrategies getStreamingSubscriptionCommandMappingStrategies() {
        return StreamingSubscriptionCommandMappingStrategies.getInstance();
    }

    public static StreamingSubscriptionEventMappingStrategies getStreamingSubscriptionEventMappingStrategies(
            final ErrorRegistry<?> errorRegistry) {
        return StreamingSubscriptionEventMappingStrategies.getInstance(errorRegistry);
    }

    public static CheckPermissionsCommandMappingStrategies getCheckPermissionsCommandMappingStrategies() {
        return CheckPermissionsCommandMappingStrategies.getInstance();
    }

    public static CheckPermissionsCommandResponseMappingStrategies
            getCheckPermissionsCommandResponseMappingStrategies() {
        return CheckPermissionsCommandResponseMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code RetrieveTimeseries} commands.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<RetrieveTimeseries> getTimeseriesQueryCommandMappingStrategies() {
        return TimeseriesQueryCommandMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code RetrieveTimeseriesResponse}.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<RetrieveTimeseriesResponse>
            getTimeseriesQueryCommandResponseMappingStrategies() {
        return TimeseriesQueryCommandResponseMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code RetrieveAggregatedTimeseries} commands.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<RetrieveAggregatedTimeseries>
            getTimeseriesAggregateCommandMappingStrategies() {
        return TimeseriesAggregateCommandMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code RetrieveAggregatedTimeseriesResponse}.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<RetrieveAggregatedTimeseriesResponse>
            getTimeseriesAggregateCommandResponseMappingStrategies() {
        return TimeseriesAggregateCommandResponseMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code ModifyTimeseriesData} commands.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<ModifyTimeseriesData> getTimeseriesModifyCommandMappingStrategies() {
        return TimeseriesModifyCommandMappingStrategies.getInstance();
    }

    /**
     * Mapping strategies for {@code ModifyTimeseriesDataResponse}.
     *
     * @return the strategies.
     * @since 4.0.0
     */
    public static MappingStrategies<ModifyTimeseriesDataResponse>
            getTimeseriesModifyCommandResponseMappingStrategies() {
        return TimeseriesModifyCommandResponseMappingStrategies.getInstance();
    }

}
