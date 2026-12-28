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
package org.eclipse.ditto.protocol.mappingstrategies;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.protocol.Adaptable;
import org.eclipse.ditto.protocol.JsonifiableMapper;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.TimeseriesDataInvalidException;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesData;

final class TimeseriesModifyCommandMappingStrategies extends AbstractMappingStrategies<ModifyTimeseriesData> {

    private static final TimeseriesModifyCommandMappingStrategies INSTANCE =
            new TimeseriesModifyCommandMappingStrategies();

    private TimeseriesModifyCommandMappingStrategies() {
        super(initMappingStrategies());
    }

    static TimeseriesModifyCommandMappingStrategies getInstance() {
        return INSTANCE;
    }

    private static Map<String, JsonifiableMapper<ModifyTimeseriesData>> initMappingStrategies() {
        final Map<String, JsonifiableMapper<ModifyTimeseriesData>> strategies = new HashMap<>();
        strategies.put(ModifyTimeseriesData.TYPE, adaptable -> {
            final DittoHeaders dittoHeaders = dittoHeadersFrom(adaptable);
            final ThingId thingId = ThingId.of(adaptable.getTopicPath().getNamespace() + ":" +
                    adaptable.getTopicPath().getEntityName());
            final JsonValue value = adaptable.getPayload().getValue()
                    .filter(JsonValue::isArray)
                    .orElseThrow(() -> TimeseriesDataInvalidException
                            .newBuilder("Expected the payload value to be a JSON array of series.")
                            .dittoHeaders(dittoHeaders)
                            .build());
            return ModifyTimeseriesData.of(thingId,
                    ModifyTimeseriesData.seriesFromJson(value.asArray(), dittoHeaders), dittoHeaders);
        });
        return strategies;
    }
}
