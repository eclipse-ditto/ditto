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

import org.eclipse.ditto.protocol.JsonifiableMapper;
import org.eclipse.ditto.things.model.ThingId;
import org.eclipse.ditto.timeseries.model.signals.commands.ModifyTimeseriesDataResponse;

final class TimeseriesModifyCommandResponseMappingStrategies
        extends AbstractMappingStrategies<ModifyTimeseriesDataResponse> {

    private static final TimeseriesModifyCommandResponseMappingStrategies INSTANCE =
            new TimeseriesModifyCommandResponseMappingStrategies();

    private TimeseriesModifyCommandResponseMappingStrategies() {
        super(initMappingStrategies());
    }

    static TimeseriesModifyCommandResponseMappingStrategies getInstance() {
        return INSTANCE;
    }

    private static Map<String, JsonifiableMapper<ModifyTimeseriesDataResponse>> initMappingStrategies() {
        final Map<String, JsonifiableMapper<ModifyTimeseriesDataResponse>> strategies = new HashMap<>();
        strategies.put(ModifyTimeseriesDataResponse.TYPE, adaptable -> ModifyTimeseriesDataResponse.of(
                ThingId.of(adaptable.getTopicPath().getNamespace() + ":" + adaptable.getTopicPath().getEntityName()),
                dittoHeadersFrom(adaptable)));
        return strategies;
    }
}
