/*
 * Copyright (c) 2017 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.internal.utils.persistence.mongo.adapters;

import org.apache.pekko.actor.ExtendedActorSystem;

/**
 * MongoDB event adapter delegating to {@code ConnectivityEventSerializer}.
 *
 * @since 4.0.0
 */
public final class ConnectivityMongoEventAdapter extends DelegatingMongoEventAdapter {

    public ConnectivityMongoEventAdapter(final ExtendedActorSystem system) {
        super(system, "org.eclipse.ditto.connectivity.service.messaging.persistence.ConnectivityEventSerializer");
    }

}
