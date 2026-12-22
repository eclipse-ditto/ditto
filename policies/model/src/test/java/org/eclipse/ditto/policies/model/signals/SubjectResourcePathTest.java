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
package org.eclipse.ditto.policies.model.signals;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.signals.WithResource;
import org.eclipse.ditto.json.JsonKey;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.policies.model.Label;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeleteSubject;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeleteSubjectResponse;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifySubject;
import org.eclipse.ditto.policies.model.signals.commands.modify.ModifySubjectResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrieveSubject;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrieveSubjectResponse;
import org.eclipse.ditto.policies.model.signals.events.SubjectCreated;
import org.eclipse.ditto.policies.model.signals.events.SubjectDeleted;
import org.eclipse.ditto.policies.model.signals.events.SubjectModified;
import org.junit.Test;

/**
 * Tests that the resource path of signals addressing a single subject contains the subject ID as one key, also if the
 * subject ID contains slashes.
 */
public final class SubjectResourcePathTest {

    private static final PolicyId POLICY_ID = PolicyId.of("org.eclipse.ditto", "subject-paths");
    private static final Label LABEL = Label.of("user");
    private static final DittoHeaders HEADERS = DittoHeaders.empty();

    @Test
    public void subjectIdIsLeafOfResourcePath() {
        final String[] subjectIds = {
                "google:me",
                "google:some/path",
                "google:https://example.com/me",
                "https://issuer.com:sub",
                "integration:user:https://api.example.com"
        };
        for (final String subjectId : subjectIds) {
            final JsonPointer expectedPath =
                    JsonPointer.of("/entries/user/subjects").addLeaf(JsonKey.of(subjectId));

            for (final WithResource signal : getSignals(SubjectId.newInstance(subjectId))) {
                assertThat((Object) signal.getResourcePath())
                        .as("%s with <%s>", signal.getClass().getSimpleName(), subjectId)
                        .isEqualTo(expectedPath);
            }
        }
    }

    private static List<WithResource> getSignals(final SubjectId subjectId) {
        final Subject subject = Subject.newInstance(subjectId);
        return Arrays.asList(
                ModifySubject.of(POLICY_ID, LABEL, subject, HEADERS),
                ModifySubjectResponse.modified(POLICY_ID, LABEL, subjectId, HEADERS),
                DeleteSubject.of(POLICY_ID, LABEL, subjectId, HEADERS),
                DeleteSubjectResponse.of(POLICY_ID, LABEL, subjectId, HEADERS),
                RetrieveSubject.of(POLICY_ID, LABEL, subjectId, HEADERS),
                RetrieveSubjectResponse.of(POLICY_ID, LABEL, subject, HEADERS),
                SubjectCreated.of(POLICY_ID, LABEL, subject, 1L, null, HEADERS, null),
                SubjectModified.of(POLICY_ID, LABEL, subject, 1L, null, HEADERS, null),
                SubjectDeleted.of(POLICY_ID, LABEL, subjectId, 1L, null, HEADERS, null)
        );
    }

}
