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
package org.eclipse.ditto.protocol.mapper;

import org.eclipse.ditto.json.JsonArrayBuilder;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.protocol.PayloadBuilder;
import org.eclipse.ditto.protocol.ProtocolFactory;
import org.eclipse.ditto.protocol.TopicPath;
import org.eclipse.ditto.timeseries.model.TimeseriesDataSeries;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;

final class TimeseriesModifySignalMapper extends AbstractSignalMapper<ModifyTimeseriesData> {

    @Override
    TopicPath getTopicPath(final ModifyTimeseriesData signal, final TopicPath.Channel channel) {
        return ProtocolFactory.newTopicPathBuilder(signal.getEntityId())
                .things()
                .twin()
                .timeseries()
                .modify()
                .build();
    }

    @Override
    void enhancePayloadBuilder(final ModifyTimeseriesData command, final PayloadBuilder payloadBuilder) {
        final JsonArrayBuilder seriesBuilder = JsonFactory.newArrayBuilder();
        for (final TimeseriesDataSeries series : command.getSeries()) {
            seriesBuilder.add(series.toJson());
        }
        payloadBuilder.withValue(seriesBuilder.build());
    }
}
