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
package org.eclipse.ditto.protocol.adapter.things;

import static java.util.Objects.requireNonNull;

import java.util.EnumSet;
import java.util.Set;

import org.eclipse.ditto.base.model.headers.translator.HeaderTranslator;
import org.eclipse.ditto.protocol.Adaptable;
import org.eclipse.ditto.protocol.TopicPath;
import org.eclipse.ditto.protocol.adapter.AbstractAdapter;
import org.eclipse.ditto.protocol.adapter.EmptyPathMatcher;
import org.eclipse.ditto.protocol.mapper.SignalMapper;
import org.eclipse.ditto.protocol.mapper.SignalMapperFactory;
import org.eclipse.ditto.protocol.mappingstrategies.MappingStrategiesFactory;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;

/**
 * Adapter for mapping a {@link ModifyTimeseriesData} command to and from an {@link Adaptable}.
 * <p>
 * Topic path: {@code <ns>/<name>/things/twin/timeseries/modify}
 *
 * @since 4.0.0
 */
public final class TimeseriesModifyCommandAdapter extends AbstractAdapter<ModifyTimeseriesData> {

    private final SignalMapper<ModifyTimeseriesData> signalMapper;

    private TimeseriesModifyCommandAdapter(final HeaderTranslator headerTranslator) {
        super(MappingStrategiesFactory.getTimeseriesModifyCommandMappingStrategies(),
                headerTranslator,
                EmptyPathMatcher.getInstance());
        this.signalMapper = SignalMapperFactory.newTimeseriesModifySignalMapper();
    }

    /**
     * Returns a new {@code TimeseriesModifyCommandAdapter}.
     *
     * @param headerTranslator translator between external and Ditto headers.
     * @return the adapter.
     */
    public static TimeseriesModifyCommandAdapter of(final HeaderTranslator headerTranslator) {
        return new TimeseriesModifyCommandAdapter(requireNonNull(headerTranslator, "headerTranslator"));
    }

    @Override
    protected String getType(final Adaptable adaptable) {
        return ModifyTimeseriesData.TYPE;
    }

    @Override
    protected Adaptable mapSignalToAdaptable(final ModifyTimeseriesData signal,
            final TopicPath.Channel channel) {
        return signalMapper.mapSignalToAdaptable(signal, channel);
    }

    @Override
    public TopicPath toTopicPath(final ModifyTimeseriesData signal, final TopicPath.Channel channel) {
        return signalMapper.mapSignalToTopicPath(signal, channel);
    }

    @Override
    public Set<TopicPath.Group> getGroups() {
        return EnumSet.of(TopicPath.Group.THINGS);
    }

    @Override
    public Set<TopicPath.Channel> getChannels() {
        return EnumSet.of(TopicPath.Channel.TWIN);
    }

    @Override
    public Set<TopicPath.Criterion> getCriteria() {
        return EnumSet.of(TopicPath.Criterion.TIMESERIES);
    }

    @Override
    public Set<TopicPath.Action> getActions() {
        return EnumSet.of(TopicPath.Action.MODIFY);
    }

    @Override
    public boolean isForResponses() {
        return false;
    }

    @Override
    public boolean supportsWildcardTopics() {
        return false;
    }
}
