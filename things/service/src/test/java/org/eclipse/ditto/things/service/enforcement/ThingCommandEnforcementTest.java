/*
 * Copyright (c) 2022 Contributors to the Eclipse Foundation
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
package org.eclipse.ditto.things.service.enforcement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.ditto.base.model.json.JsonSchemaVersion.V_2;
import static org.eclipse.ditto.policies.model.SubjectIssuer.GOOGLE;
import static org.eclipse.ditto.things.service.enforcement.TestSetup.THING_ID;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSelection;
import org.apache.pekko.pattern.StatusReply;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.assertj.core.api.Assertions;
import org.eclipse.ditto.base.model.auth.AuthorizationContext;
import org.eclipse.ditto.base.model.auth.AuthorizationSubject;
import org.eclipse.ditto.base.model.auth.DittoAuthorizationContextType;
import org.eclipse.ditto.base.model.common.HttpStatus;
import org.eclipse.ditto.base.model.exceptions.DittoHeaderInvalidException;
import org.eclipse.ditto.base.model.exceptions.DittoRuntimeException;
import org.eclipse.ditto.base.model.headers.DittoHeaderDefinition;
import org.eclipse.ditto.base.model.headers.DittoHeaders;
import org.eclipse.ditto.base.model.headers.DittoHeadersBuilder;
import org.eclipse.ditto.base.model.headers.WithDittoHeaders;
import org.eclipse.ditto.base.model.headers.contenttype.ContentType;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatcher;
import org.eclipse.ditto.base.model.headers.entitytag.EntityTagMatchers;
import org.eclipse.ditto.base.model.json.FieldType;
import org.eclipse.ditto.base.model.json.JsonSchemaVersion;
import org.eclipse.ditto.internal.utils.cluster.SignalAccepted;
import org.eclipse.ditto.internal.utils.tracing.DittoTracingInitResource;
import org.eclipse.ditto.json.JsonFactory;
import org.eclipse.ditto.json.JsonObject;
import org.eclipse.ditto.json.JsonPointer;
import org.eclipse.ditto.json.JsonValue;
import org.eclipse.ditto.policies.enforcement.PolicyEnforcer;
import org.eclipse.ditto.policies.model.EffectedPermissions;
import org.eclipse.ditto.policies.model.ImportableType;
import org.eclipse.ditto.policies.model.Permissions;
import org.eclipse.ditto.policies.model.PoliciesModelFactory;
import org.eclipse.ditto.policies.model.PoliciesResourceType;
import org.eclipse.ditto.policies.model.Policy;
import org.eclipse.ditto.policies.model.PolicyId;
import org.eclipse.ditto.policies.model.PolicyIdInvalidException;
import org.eclipse.ditto.policies.model.Subject;
import org.eclipse.ditto.policies.model.SubjectId;
import org.eclipse.ditto.policies.model.enforcers.Enforcer;
import org.eclipse.ditto.policies.model.signals.commands.exceptions.PolicyNotAccessibleException;
import org.eclipse.ditto.policies.model.signals.commands.modify.CreatePolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.CreatePolicyResponse;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicy;
import org.eclipse.ditto.policies.model.signals.commands.modify.DeletePolicyResponse;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicy;
import org.eclipse.ditto.policies.model.signals.commands.query.RetrievePolicyResponse;
import org.eclipse.ditto.things.api.Permission;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThing;
import org.eclipse.ditto.things.api.commands.sudo.SudoRetrieveThingResponse;
import org.eclipse.ditto.things.model.Attributes;
import org.eclipse.ditto.things.model.Feature;
import org.eclipse.ditto.things.model.Thing;
import org.eclipse.ditto.things.model.ThingBuilder;
import org.eclipse.ditto.things.model.ThingsModelFactory;
import org.eclipse.ditto.things.model.signals.commands.ThingCommand;
import org.eclipse.ditto.things.model.signals.commands.exceptions.AttributesNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.FeatureNotModifiableException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.LiveChannelConditionNotAllowedException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.PolicyInvalidException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingConditionFailedException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingConditionInvalidException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingConflictException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotAccessibleException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotCreatableException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingNotModifiableException;
import org.eclipse.ditto.things.model.signals.commands.exceptions.ThingUnavailableException;
import org.eclipse.ditto.things.model.signals.commands.modify.CreateThing;
import org.eclipse.ditto.things.model.signals.commands.modify.CreateThingResponse;
import org.eclipse.ditto.things.model.signals.commands.modify.MergeThing;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyAttribute;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyAttributeResponse;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeature;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyFeatureResponse;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyPolicyId;
import org.eclipse.ditto.things.model.signals.commands.modify.ModifyPolicyIdResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttribute;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributeResponse;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveAttributes;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveFeature;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThing;
import org.eclipse.ditto.things.model.signals.commands.query.RetrieveThingResponse;
import org.eclipse.ditto.wot.validation.WotThingModelPayloadValidationException;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;

import scala.concurrent.duration.Duration;

/**
 * Tests {@link org.eclipse.ditto.things.service.persistence.actors.ThingSupervisorActor} and its
 * {@link org.eclipse.ditto.things.service.enforcement.ThingEnforcement} for "twin" related commands enforced by
 * {@link org.eclipse.ditto.things.service.enforcement.ThingCommandEnforcement}.
 */
@SuppressWarnings({"squid:S3599", "squid:S1171"})
public final class ThingCommandEnforcementTest extends AbstractThingEnforcementTest {

    @ClassRule
    public static final DittoTracingInitResource DITTO_TRACING_INIT_RESOURCE =
            DittoTracingInitResource.disableDittoTracing();

    @Rule
    public final TestName testName = new TestName();

    @Test
    public void rejectByPolicy() {
        final PolicyId policyId = PolicyId.of("empty:policy");
        final JsonObject thingWithEmptyPolicy = TestSetup.newThingWithPolicyId(policyId);
        final Policy emptyPolicy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithEmptyPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(emptyPolicy))));

        new TestKit(system) {{
            supervisor.tell(getReadCommand(), getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);

            // the requester has no permission at all, so the existence of the thing must not be revealed:
            supervisor.tell(getModifyCommand(), getRef());

            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    @Test
    public void rejectRetrieveAndMergeAttributesWithoutAnyPermissionLikeForNonexistentThing() {
        final PolicyId policyId = PolicyId.of("empty:policy");
        final Policy emptyPolicy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(emptyPolicy))));

        new TestKit(system) {{
            supervisor.tell(RetrieveAttributes.of(THING_ID, headers()), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            final ThingNotAccessibleException retrieveError = expectMsgClass(ThingNotAccessibleException.class);
            assertThat(retrieveError.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);

            supervisor.tell(getMergeAttributesCommand(headers()), getRef());
            final ThingNotAccessibleException mergeError = expectMsgClass(ThingNotAccessibleException.class);
            assertThat(mergeError.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);

            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    @Test
    public void rejectModifyWithConditionWithoutAnyPermissionLikeForNonexistentThing() {
        final PolicyId policyId = PolicyId.of("empty:policy");
        final Policy emptyPolicy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(emptyPolicy))));

        new TestKit(system) {{
            final DittoHeaders dittoHeaders = headers().toBuilder()
                    .condition("eq(attributes/testAttr,\"testString\")")
                    .build();
            supervisor.tell(getModifyCommand(dittoHeaders), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            // not a ThingConditionFailedException, which would reveal the existence of the thing:
            expectMsgClass(ThingNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    @Test
    public void rejectModifyWithReadPermissionWithSpecificError() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("read-only")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            supervisor.tell(getModifyCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            expectMsgClass(FeatureNotModifiableException.class);

            supervisor.tell(getMergeAttributesCommand(headers()), getRef());
            final ThingNotModifiableException mergeError = expectMsgClass(ThingNotModifiableException.class);
            assertThat(mergeError.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);

            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    @Test
    public void rejectRetrieveAttributesWithPartialReadPermissionWithSpecificError() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("features-reader")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.of("/features")),
                        Permissions.newInstance(Permission.READ))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            supervisor.tell(RetrieveAttributes.of(THING_ID, headers()), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            expectMsgClass(AttributesNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    @Test
    public void rejectModifyWithOnlyMessagePermissionWithSpecificError() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("message-sender")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.messageResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            supervisor.tell(getModifyCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            expectMsgClass(FeatureNotModifiableException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    @Test
    public void thingExistenceIsHiddenOnlyWithoutAnyPermissionAndWhenEnabled() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final AuthorizationContext authorizationContext = headers().getAuthorizationContext();
        final Enforcer withoutPermission = PolicyEnforcer.of(PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("other")
                .setSubject(GOOGLE, "other-subject")
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build()).getEnforcer();
        final Enforcer withRevokedPermission = PolicyEnforcer.of(PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("revoked")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setRevokedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build()).getEnforcer();
        final Enforcer withWritePermissionOnAttribute =
                PolicyEnforcer.of(PoliciesModelFactory.newPolicyBuilder(policyId)
                        .forLabel("attribute-writer")
                        .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                        .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.of("/attributes/a")),
                                Permissions.newInstance(Permission.WRITE))
                        .build()).getEnforcer();
        final Enforcer withReadPermissionOnMessages = PolicyEnforcer.of(PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("message-reader")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.messageResource(JsonPointer.of("/inbox")),
                        Permissions.newInstance(Permission.READ))
                .build()).getEnforcer();

        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withoutPermission, authorizationContext, true))
                .isTrue();
        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withRevokedPermission, authorizationContext,
                true)).isTrue();
        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withWritePermissionOnAttribute,
                authorizationContext, true)).isFalse();
        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withReadPermissionOnMessages,
                authorizationContext, true)).isFalse();

        // legacy behavior when the feature toggle is disabled:
        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withoutPermission, authorizationContext, false))
                .isFalse();
        assertThat(ThingCommandEnforcement.isThingExistenceToBeHidden(withRevokedPermission, authorizationContext,
                false)).isFalse();
    }

    @Test
    public void rejectQueryWhenPolicyEntryDoesNotApplyToThingNamespace() {
        final PolicyId policyId = PolicyId.of("scoped:policy");
        final JsonObject thingWithPolicy = TestSetup.newThingWithPolicyId(policyId);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .set(PoliciesModelFactory.newPolicyEntry("scoped-reader",
                        Collections.singletonList(
                                Subject.newInstance(SubjectId.newInstance("google:" + TestSetup.SUBJECT_ID))),
                        Collections.singletonList(PoliciesModelFactory.newResource("thing", "/",
                                EffectedPermissions.newInstance(
                                        Permissions.newInstance(Permission.READ),
                                        Permissions.none()))),
                        Arrays.asList("other.namespace", "other.namespace.*"),
                        ImportableType.IMPLICIT,
                        Collections.emptySet()))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            supervisor.tell(getReadCommand(), getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
        }};
    }

    @Test
    public void rejectQueryByThingNotAccessibleException() {
        final DittoRuntimeException error = ThingNotAccessibleException.newBuilder(THING_ID).build();
        when(policyEnforcerProvider.getPolicyEnforcer(null))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        new TestKit(system) {{
            supervisor.tell(getReadCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(error);
            fishForMessage(Duration.create(500, TimeUnit.MILLISECONDS), "error", msg -> msg.equals(error));
        }};
    }

    @Test
    public void rejectUpdateByThingNotAccessibleException() {
        final DittoRuntimeException error = ThingNotAccessibleException.newBuilder(THING_ID).build();
        when(policyEnforcerProvider.getPolicyEnforcer(null))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        new TestKit(system) {{
            supervisor.tell(getModifyCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(error);
            expectMsgClass(ThingNotAccessibleException.class);
        }};
    }

    @Test
    public void rejectQueryByPolicyNotAccessibleExceptionWhenThingExists() {
        final PolicyId policyId = PolicyId.of("not:accessible");
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.failedStage(PolicyNotAccessibleException.newBuilder(policyId).build()));

        new TestKit(system) {{
            supervisor.tell(getReadCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            // as no requester has any permission without a policy, the existence of the thing must not be revealed:
            final DittoRuntimeException error = TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            assertThat(error.getMessage()).contains(THING_ID).doesNotContain(policyId);
        }};
    }

    @Test
    public void rejectUpdateByPolicyNotAccessibleExceptionWhenThingExists() {
        final PolicyId policyId = PolicyId.of("not:accessible");
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.failedStage(PolicyNotAccessibleException.newBuilder(policyId).build()));
        new TestKit(system) {{
            supervisor.tell(getModifyCommand(), getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            // as no requester has any permission without a policy, the existence of the thing must not be revealed:
            final DittoRuntimeException error = TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            assertThat(error.getMessage()).contains(THING_ID).doesNotContain(policyId);
        }};
    }

    @Test
    public void rejectCreateByOwnPolicy() {
        final PolicyId policyId = PolicyId.of("empty:policy");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("dummy")
                .setSubject(GOOGLE, "not-subject")
                .setGrantedPermissions(PoliciesResourceType.policyResource("/"),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        final Thing thing = newThing().build();
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, policy.toJson(), headers());
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(policyId, policy, headers()));
            //Ensure that created policy is deleted after failed authorization of CreateThing
            final DeletePolicy deletePolicy = policiesShardRegionProbe.expectMsgClass(DeletePolicy.class);
            assertThat(deletePolicy.getDittoHeaders().isSudo()).isTrue();
            assertThat(deletePolicy.getDittoHeaders().isResponseRequired()).isTrue();
            assertThat(deletePolicy.getEntityId().toString()).hasToString(policyId.toString());
            policiesShardRegionProbe.reply(DeletePolicyResponse.of(policyId, deletePolicy.getDittoHeaders()));

            TestSetup.fishForMsgClass(this, ThingNotModifiableException.class);
        }};

    }

    @Test
    public void acceptByPolicy() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final JsonObject thingWithPolicy = TestSetup.newThingWithPolicyId(policyId);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final ThingCommand<?> write = getModifyCommand();
            supervisor.tell(write, getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            final ThingCommand<?> expectedWriteCommand = addReadSubjectHeader(write,
                    SubjectId.newInstance(GOOGLE, TestSetup.SUBJECT_ID));
            thingPersistenceActorProbe.expectMsg(expectedWriteCommand);
            final ModifyFeatureResponse modifyFeatureResponse =
                    ModifyFeatureResponse.modified(THING_ID, "x", headers());
            thingPersistenceActorProbe.reply(modifyFeatureResponse);
            expectMsg(modifyFeatureResponse);

            final ThingCommand<?> read = getReadCommand();
            final RetrieveThingResponse retrieveThingResponse =
                    RetrieveThingResponse.of(THING_ID, JsonFactory.newObject(), DittoHeaders.empty());
            supervisor.tell(read, getRef());

            final ThingCommand<?> expectedReadCommand = addReadSubjectHeader(read,
                    SubjectId.newInstance(GOOGLE, TestSetup.SUBJECT_ID));
            thingPersistenceActorProbe.expectMsg(expectedReadCommand);
            thingPersistenceActorProbe.reply(retrieveThingResponse);

            expectMsg(retrieveThingResponse);
        }};
    }

    @Test
    public void fireAndForgetModifyIsAnsweredWithSignalAcceptedAfterPersistenceAck() {
        final PolicyId policyId = mockReadWritePolicy();

        new TestKit(system) {{
            supervisor.tell(getModifyCommand(fireAndForgetHeaders(true)), getRef());
            expectAndAnswerSudoRetrieveThing(
                    SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty()));

            final ThingCommand<?> forwarded = thingPersistenceActorProbe.expectMsgClass(ThingCommand.class);
            assertThat(forwarded.getDittoHeaders())
                    .doesNotContainKey(DittoHeaderDefinition.REPLY_SIGNAL_ACCEPTED.getKey());
            expectNoMessage(java.time.Duration.ofMillis(200));

            thingPersistenceActorProbe.reply(StatusReply.ack());
            expectMsgClass(SignalAccepted.class);
            expectNoMessage();
        }};
    }

    @Test
    public void fireAndForgetModifyWithoutReplySignalAcceptedHeaderIsNotAnswered() {
        final PolicyId policyId = mockReadWritePolicy();

        new TestKit(system) {{
            supervisor.tell(getModifyCommand(fireAndForgetHeaders(false)), getRef());
            expectAndAnswerSudoRetrieveThing(
                    SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty()));

            thingPersistenceActorProbe.expectMsgClass(ThingCommand.class);
            thingPersistenceActorProbe.reply(StatusReply.ack());
            expectNoMessage();
        }};
    }

    @Test
    public void fireAndForgetModifyRejectedByWotValidationIsAnsweredWithErrorOnly() {
        final PolicyId policyId = mockReadWritePolicy();

        new TestKit(system) {{
            supervisor.tell(getModifyCommand(fireAndForgetHeaders(true)), getRef());
            expectAndAnswerSudoRetrieveThing(
                    SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty()));

            thingPersistenceActorProbe.expectMsgClass(ThingCommand.class);
            final WotThingModelPayloadValidationException error =
                    WotThingModelPayloadValidationException.newBuilder("attribute is not valid")
                            .dittoHeaders(headers())
                            .build();
            thingPersistenceActorProbe.reply(StatusReply.error(error));

            expectMsgClass(WotThingModelPayloadValidationException.class);
            expectNoMessage();
        }};
    }

    @Test
    public void acceptByPolicyWithRevokeOnAttribute() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final JsonObject thingWithPolicy = newThingWithAttributeWithPolicyId(policyId);
        final JsonPointer attributePointer = JsonPointer.of("/attributes/testAttr");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setRevokedPermissions(PoliciesResourceType.thingResource(attributePointer),
                        Permissions.newInstance(Permission.READ))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));


        new TestKit(system) {{
            final ThingCommand<?> modifyCommand = getModifyCommand();
            supervisor.tell(modifyCommand, getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            final ThingCommand<?> expectedModifyCommand = addReadSubjectHeader(modifyCommand,
                    SubjectId.newInstance(GOOGLE, TestSetup.SUBJECT_ID));
            thingPersistenceActorProbe.expectMsg(expectedModifyCommand);

            final RetrieveThingResponse retrieveThingResponseWithAttr =
                    RetrieveThingResponse.of(THING_ID, thingWithPolicy, headers());

            supervisor.tell(getReadCommand(), getRef());
            thingPersistenceActorProbe.reply(retrieveThingResponseWithAttr);

            final JsonObject jsonObjectWithoutAttr = JsonObject.newBuilder()
                    // thingId, _namespace, _revision are re-added by the entity-identity/audit
                    // allowlist (THING_QUERY_COMMAND_RESPONSE_ALLOWLIST); ordering follows the
                    // allowlist declaration order in ThingCommandEnforcement.
                    .set("thingId", "thing:id")
                    .set("_namespace", "thing")
                    .set("_revision", 1)
                    .set("policyId","policy:id")
                    .set("attributes",JsonObject.empty())
                    .build();
            final RetrieveThingResponse retrieveThingResponseWithoutAttr =
                    RetrieveThingResponse.of(THING_ID, jsonObjectWithoutAttr, headers());
            expectMsg(retrieveThingResponseWithoutAttr);
        }};
    }

    @Test
    public void enforceConditionAndLiveChannelCondition() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final JsonObject thing = newThingWithAttributeWithPolicyId(policyId).toBuilder()
                .set(JsonPointer.of("/features/revokedFeature/properties/right"), "revoked")
                .set(JsonPointer.of("/features/grantedFeature/properties/right"), "granted")
                .build();
        final JsonPointer revokedFeaturePointer = JsonPointer.of("/features/revokedFeature");

        // GIVEN: policy revoke READ on 1 feature
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setRevokedPermissions(PoliciesResourceType.thingResource(revokedFeaturePointer),
                        Permissions.newInstance(Permission.READ))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thing, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{

            // WHEN: Condition is set on a readable feature
            final var conditionalRetrieveThing1 =
                    getRetrieveThing(builder -> builder.condition("exists(features/grantedFeature)"));
            supervisor.tell(conditionalRetrieveThing1, getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            final ThingCommand<?> expectedReadCommand = addReadSubjectHeader(conditionalRetrieveThing1,
                    SubjectId.newInstance(GOOGLE, TestSetup.SUBJECT_ID));
            thingPersistenceActorProbe.expectMsg(expectedReadCommand);
            final RetrieveThingResponse retrieveThingResponse = RetrieveThingResponse.of(THING_ID, thing, headers());
            thingPersistenceActorProbe.reply(retrieveThingResponse);

            // THEN: The command is authorized and response is forwarded
            final var response1 = expectMsgClass(RetrieveThingResponse.class);
            Assertions.assertThat(response1.getThing().toJson().get(revokedFeaturePointer))
                    .describedAs("Revoked feature should be filtered out: " + response1.getThing())
                    .isEmpty();

            // WHEN: Condition is set on an unreadable feature
            final var conditionalRetrieveThing2 =
                    getRetrieveThing(builder -> builder.condition("exists(features/revokedFeature)"));
            supervisor.tell(conditionalRetrieveThing2, getRef());

            // THEN: The command is rejected
            expectMsgClass(ThingConditionFailedException.class);

            // WHEN: Live channel condition is set on an unreadable feature
            final var conditionalRetrieveThing3 = getRetrieveThing(builder ->
                    builder.liveChannelCondition("exists(features/revokedFeature)").channel("live"));
            supervisor.tell(conditionalRetrieveThing3, getRef());

            // THEN: The command is rejected
            expectMsgClass(ThingConditionFailedException.class);

            // WHEN: Condition is set on a readable feature and live channel condition on an unreadable feature
            final var conditionalRetrieveThing4 = getRetrieveThing(builder ->
                    builder.condition("exists(features/grantedFeature)")
                            .liveChannelCondition("eq(features/revokedFeature/properties/right,\"revoked\")"));
            supervisor.tell(conditionalRetrieveThing4, getRef());

            // THEN: The command is rejected without reaching the persistence
            expectMsgClass(ThingConditionFailedException.class);
            thingPersistenceActorProbe.expectNoMessage();

            // WHEN: Condition is set on an unreadable feature and live channel condition on a readable feature
            final var conditionalRetrieveThing5 = getRetrieveThing(builder ->
                    builder.condition("exists(features/revokedFeature)")
                            .liveChannelCondition("exists(features/grantedFeature)"));
            supervisor.tell(conditionalRetrieveThing5, getRef());

            // THEN: The command is rejected without reaching the persistence
            expectMsgClass(ThingConditionFailedException.class);
            thingPersistenceActorProbe.expectNoMessage();

            // WHEN: Condition and live channel condition are set on a readable feature
            final var conditionalRetrieveThing6 = getRetrieveThing(builder ->
                    builder.condition("exists(features/grantedFeature)")
                            .liveChannelCondition("exists(features/grantedFeature)"));
            supervisor.tell(conditionalRetrieveThing6, getRef());

            // THEN: The command is authorized
            thingPersistenceActorProbe.expectMsg(addReadSubjectHeader(conditionalRetrieveThing6,
                    SubjectId.newInstance(GOOGLE, TestSetup.SUBJECT_ID)));
        }};
    }

    @Test
    public void enforceLiveChannelConditionOnModifyCommandFails() {
        final PolicyId policyId = PolicyId.of("policy:id");

        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();

        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(newThingWithAttributeWithPolicyId(policyId), DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            // WHEN: Live channel condition is set on an unreadable feature
            final DittoHeaders dittoHeadersWithLiveChannelCondition = DittoHeaders.newBuilder(headers())
                    .liveChannelCondition("exists(thingId)")
                    .build();

            final ThingCommand<?> modifyCommand = getModifyCommand(dittoHeadersWithLiveChannelCondition);
            supervisor.tell(modifyCommand, getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            // THEN: The command is rejected
            thingPersistenceActorProbe.expectNoMessage();
            final LiveChannelConditionNotAllowedException response =
                    TestSetup.fishForMsgClass(this, LiveChannelConditionNotAllowedException.class);

            Assertions.assertThat(WithDittoHeaders.getCorrelationId(response))
                    .isEqualTo(WithDittoHeaders.getCorrelationId(modifyCommand));
        }};
    }

    @Test
    public void rejectConditionHeadersOnWotThingDescriptionRequests() {
        final PolicyId policyId = mockReadWritePolicy();
        final String tdContentType = ContentType.APPLICATION_TD_JSON.getValue();

        new TestKit(system) {{
            // WHEN: a TD is requested with a condition
            supervisor.tell(getRetrieveThing(builder -> builder.accept(tdContentType)
                    .condition("eq(attributes/testAttr,\"testString\")")), getRef());
            expectAndAnswerSudoRetrieveThing(
                    SudoRetrieveThingResponse.of(TestSetup.newThingWithPolicyId(policyId), DittoHeaders.empty()));

            // THEN: the command is rejected without reaching the persistence
            final DittoHeaderInvalidException conditionError = expectMsgClass(DittoHeaderInvalidException.class);
            assertThat(conditionError.getMessage()).contains(DittoHeaderDefinition.CONDITION.getKey());
            thingPersistenceActorProbe.expectNoMessage();

            // WHEN: a TD is requested with a live channel condition
            supervisor.tell(getRetrieveThing(builder -> builder.accept(tdContentType)
                    .liveChannelCondition("eq(attributes/testAttr,\"testString\")")), getRef());

            // THEN: the command is rejected without reaching the persistence
            final DittoHeaderInvalidException liveChannelConditionError =
                    expectMsgClass(DittoHeaderInvalidException.class);
            assertThat(liveChannelConditionError.getMessage())
                    .contains(DittoHeaderDefinition.LIVE_CHANNEL_CONDITION.getKey());
            thingPersistenceActorProbe.expectNoMessage();

            // WHEN: a feature TD is requested with a condition
            supervisor.tell(RetrieveFeature.of(THING_ID, "x", headers().toBuilder()
                    .accept(tdContentType)
                    .condition("exists(features/x)")
                    .build()), getRef());

            // THEN: the command is rejected without reaching the persistence
            expectMsgClass(DittoHeaderInvalidException.class);
            thingPersistenceActorProbe.expectNoMessage();

            // WHEN: a TD is requested without conditions
            final RetrieveThing tdRequest = getRetrieveThing(builder -> builder.accept(tdContentType));
            supervisor.tell(tdRequest, getRef());

            // THEN: the command is forwarded to the persistence
            thingPersistenceActorProbe.expectMsgClass(RetrieveThing.class);
        }};
    }

    @Test
    public void acceptCreateByInlinePolicy() {
        final PolicyId policyId = PolicyId.of(THING_ID);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setRevision(1)
                .build();
        final Thing thing = newThing().build();
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, policy.toJson(), headers());
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(policyId, policy, headers()));

            final CreateThing expectedCreateThing = addReadSubjectHeader(
                    CreateThing.of(thing.setPolicyId(policyId), policy.toJson(), headers()));
            thingPersistenceActorProbe.expectMsg(expectedCreateThing);
            final CreateThingResponse createThingResponse = CreateThingResponse.of(thing, headers());
            thingPersistenceActorProbe.reply(createThingResponse);

            final CreateThingResponse expectedCreateThingResponse = expectMsgClass(CreateThingResponse.class);
            assertThat(expectedCreateThingResponse.getThingCreated().orElse(null)).isEqualTo(thing);
        }};
    }

    @Test
    public void acceptCreateByImplicitPolicy() {
        final Thing thing = newThing().build();
        final PolicyId policyId = PolicyId.of(THING_ID);
        final Policy policy = provideDefaultImplicitPolicy(policyId);
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, null, headers());
            // first Thing command triggers cache load
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(policyId, policy, headers()));

            final CreateThing expectedCreateThing = addReadSubjectHeader(
                    CreateThing.of(thing.setPolicyId(policyId), null, headers()), TestSetup.SUBJECT);
            thingPersistenceActorProbe.expectMsg(expectedCreateThing);
            final CreateThingResponse createThingResponse = CreateThingResponse.of(thing, headers());
            thingPersistenceActorProbe.reply(createThingResponse);

            // cache should be invalidated before response is sent
            expectMsg(createThingResponse);
        }};
    }

    /**
     * A CreateThing for an already existing Thing is rejected by the persistence actor (ThingConflictException).
     * The supervisor then "rolls back" a policy created for that CreateThing. It must not delete the policy which was
     * created for an earlier, successful CreateThing of the same Thing.
     */
    @Test
    public void rejectedCreateOfExistingThingDoesNotDeletePolicyCreatedByEarlierCreate() {
        final Thing thing = newThing().build();
        final PolicyId implicitPolicyId = PolicyId.of(THING_ID);
        final Policy implicitPolicy = provideDefaultImplicitPolicy(implicitPolicyId);
        when(policyEnforcerProvider.getPolicyEnforcer(implicitPolicyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(implicitPolicy))));

        final PolicyId otherPolicyId = PolicyId.of("other:policy");
        final Policy otherPolicy = PoliciesModelFactory.newPolicyBuilder(otherPolicyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        when(policyEnforcerProvider.getPolicyEnforcer(otherPolicyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(otherPolicy))));

        new TestKit(system) {{
            // GIVEN: the Thing was successfully created with an implicitly created policy
            supervisor.tell(CreateThing.of(thing, null, headers()), getRef());
            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(implicitPolicyId, implicitPolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(CreateThingResponse.of(thing, headers()));
            expectMsgClass(CreateThingResponse.class);

            // WHEN: another CreateThing for the same (existing) Thing references another policy
            supervisor.tell(CreateThing.of(thing.setPolicyId(otherPolicyId), null, headers()), getRef());
            expectAndAnswerRetrievePolicy(otherPolicyId,
                    RetrievePolicyResponse.of(otherPolicyId, otherPolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(ThingConflictException.newBuilder(THING_ID)
                    .dittoHeaders(headers())
                    .build());

            // THEN: the policy of the existing Thing is NOT deleted and the requester gets the conflict
            policiesShardRegionProbe.expectNoMessage();
            TestSetup.fishForMsgClass(this, ThingConflictException.class);
        }};
    }

    /**
     * The enforcer reports a policy it created for a CreateThing asynchronously, so the report can arrive late, e.g.
     * after the supervisor's enforcement of that CreateThing timed out, while the next CreateThing is processed. If
     * that next CreateThing fails, the policy created for the earlier CreateThing must not be rolled back.
     */
    @Test
    public void failedCreateDoesNotRollBackPolicyReportedLateForAnotherCreate() {
        final PolicyId referencedPolicyId = PolicyId.of("referenced:policy");
        final Policy referencedPolicy = policyGrantingRequesterThingAndPolicyAccess(referencedPolicyId);
        stubPolicyEnforcer(referencedPolicyId, referencedPolicy);

        new TestKit(system) {{
            // GIVEN: a CreateThing referencing an existing policy is processed
            supervisor.tell(CreateThing.of(newThing().setPolicyId(referencedPolicyId).build(), null, headers()),
                    getRef());
            expectAndAnswerRetrievePolicy(referencedPolicyId,
                    RetrievePolicyResponse.of(referencedPolicyId, referencedPolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);

            // AND: the enforcer reports late that it created this policy for an earlier CreateThing
            supervisor.tell(new ThingPolicyCreated(THING_ID, referencedPolicyId,
                    headers().toBuilder().correlationId("earlier-create-thing").build()), getRef());

            // WHEN: the CreateThing fails at the persistence actor
            thingPersistenceActorProbe.reply(ThingUnavailableException.newBuilder(THING_ID)
                    .dittoHeaders(headers())
                    .build());

            // THEN: the referenced policy is NOT deleted and the requester gets the error
            TestSetup.fishForMsgClass(this, ThingUnavailableException.class);
            policiesShardRegionProbe.expectNoMessage();
        }};
    }

    /**
     * A CreateThing for which the enforcer created a policy fails at the persistence actor. The policy reported for
     * this very CreateThing is rolled back.
     */
    @Test
    public void failedCreateRollsBackPolicyReportedForIt() {
        final PolicyId referencedPolicyId = PolicyId.of("referenced:policy");
        final Policy referencedPolicy = policyGrantingRequesterThingAndPolicyAccess(referencedPolicyId);
        stubPolicyEnforcer(referencedPolicyId, referencedPolicy);

        new TestKit(system) {{
            // GIVEN: a CreateThing is processed for which the enforcer reports a created policy
            supervisor.tell(CreateThing.of(newThing().setPolicyId(referencedPolicyId).build(), null, headers()),
                    getRef());
            expectAndAnswerRetrievePolicy(referencedPolicyId,
                    RetrievePolicyResponse.of(referencedPolicyId, referencedPolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            supervisor.tell(new ThingPolicyCreated(THING_ID, referencedPolicyId, headers()), getRef());

            // WHEN: the CreateThing fails at the persistence actor
            thingPersistenceActorProbe.reply(ThingUnavailableException.newBuilder(THING_ID)
                    .dittoHeaders(headers())
                    .build());

            // THEN: the policy is deleted
            final DeletePolicy deletePolicy = policiesShardRegionProbe.expectMsgClass(DeletePolicy.class);
            assertThat((CharSequence) deletePolicy.getEntityId()).isEqualTo(referencedPolicyId);
        }};
    }

    /**
     * A CreateThing for an existing Thing which references a policy of the requester is rejected by the persistence
     * actor. Subsequent commands must still be authorized against the persisted policy of the Thing and not against
     * the policy referenced in the rejected CreateThing.
     */
    @Test
    public void rejectedCreateOfExistingThingWithReferencedPolicyDoesNotChangeEnforcement() {
        final PolicyId thingsPolicyId = PolicyId.of("owner:policy");
        final PolicyId requestersPolicyId = PolicyId.of("requester:policy");
        final Policy requestersPolicy = policyGrantingRequesterThingAndPolicyAccess(requestersPolicyId);
        stubPolicyEnforcer(thingsPolicyId, policyGrantingOtherSubjectThingAccess(thingsPolicyId));
        stubPolicyEnforcer(requestersPolicyId, requestersPolicy);

        new TestKit(system) {{
            // GIVEN: a CreateThing for the existing Thing referencing the requester's policy is rejected
            supervisor.tell(CreateThing.of(newThing().setPolicyId(requestersPolicyId).build(), null, headers()),
                    getRef());
            expectAndAnswerRetrievePolicy(requestersPolicyId,
                    RetrievePolicyResponse.of(requestersPolicyId, requestersPolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(ThingConflictException.newBuilder(THING_ID)
                    .dittoHeaders(headers())
                    .build());
            TestSetup.fishForMsgClass(this, ThingConflictException.class);

            // WHEN: the requester reads the Thing
            supervisor.tell(getReadCommand(), getRef());

            // THEN: the persisted policy ID is used for enforcement, which does not grant the requester access
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(thingsPolicyId), DittoHeaders.empty()));
            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    /**
     * A CreateThing for an existing Thing with an inline policy is rejected by the persistence actor. The inline
     * policy created for this CreateThing must be rolled back and subsequent commands must be authorized against the
     * persisted policy of the Thing.
     */
    @Test
    public void rejectedCreateOfExistingThingWithInlinePolicyRollsBackItsPolicyAndDoesNotChangeEnforcement() {
        final PolicyId thingsPolicyId = PolicyId.of("owner:policy");
        final PolicyId inlinePolicyId = PolicyId.of("requester:inline-policy");
        final Policy inlinePolicy = policyGrantingRequesterThingAndPolicyAccess(inlinePolicyId);
        stubPolicyEnforcer(thingsPolicyId, policyGrantingOtherSubjectThingAccess(thingsPolicyId));
        stubPolicyEnforcer(inlinePolicyId, inlinePolicy);

        new TestKit(system) {{
            // GIVEN: a CreateThing for the existing Thing with an inline policy is rejected
            supervisor.tell(CreateThing.of(newThing().setPolicyId(inlinePolicyId).build(), inlinePolicy.toJson(),
                    headers()), getRef());
            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(inlinePolicyId, inlinePolicy, headers()));
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(ThingConflictException.newBuilder(THING_ID)
                    .dittoHeaders(headers())
                    .build());

            // THEN: the policy created for this CreateThing is rolled back
            final DeletePolicy deletePolicy = policiesShardRegionProbe.expectMsgClass(DeletePolicy.class);
            assertThat((CharSequence) deletePolicy.getEntityId()).isEqualTo(inlinePolicyId);
            policiesShardRegionProbe.reply(DeletePolicyResponse.of(inlinePolicyId, deletePolicy.getDittoHeaders()));
            TestSetup.fishForMsgClass(this, ThingConflictException.class);

            // WHEN: the requester reads the Thing
            supervisor.tell(getReadCommand(), getRef());

            // THEN: the persisted policy ID is used for enforcement, which does not grant the requester access
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(thingsPolicyId), DittoHeaders.empty()));
            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    /**
     * A CreateThing referencing a policy which can't be retrieved fails during enforcement. Subsequent commands of the
     * Thing's owner must still be authorized against the persisted policy of the Thing.
     */
    @Test
    public void failedCreateWithInaccessiblePolicyDoesNotChangeEnforcement() {
        final PolicyId thingsPolicyId = PolicyId.of("owner:policy");
        final PolicyId inaccessiblePolicyId = PolicyId.of("not:accessible");
        stubPolicyEnforcer(thingsPolicyId, policyGrantingRequesterThingAndPolicyAccess(thingsPolicyId));
        when(policyEnforcerProvider.getPolicyEnforcer(inaccessiblePolicyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

        new TestKit(system) {{
            // GIVEN: a CreateThing referencing a policy which can't be retrieved fails
            supervisor.tell(CreateThing.of(newThing().setPolicyId(inaccessiblePolicyId).build(), null, headers()),
                    getRef());
            expectAndAnswerRetrievePolicy(inaccessiblePolicyId,
                    PolicyNotAccessibleException.newBuilder(inaccessiblePolicyId).dittoHeaders(headers()).build());
            TestSetup.fishForMsgClass(this, PolicyNotAccessibleException.class);

            // WHEN: the owner reads the Thing
            final ThingCommand<?> retrieveThing = getReadCommand();
            supervisor.tell(retrieveThing, getRef());

            // THEN: the persisted policy ID is used for enforcement, which grants the owner access
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(thingsPolicyId), DittoHeaders.empty()));
            thingPersistenceActorProbe.expectMsgClass(RetrieveThing.class);
        }};
    }

    /**
     * A ModifyPolicyId changes which policy authorizes the Thing. When the policy ID was not cached yet, the policy ID
     * retrieved for enforcing the ModifyPolicyId must not be cached, as it is outdated once the command is applied.
     */
    @Test
    public void policyIdIsReadAgainAfterModifyPolicyIdWithEmptyCache() {
        final PolicyId oldPolicyId = PolicyId.of("old:policy");
        final PolicyId newPolicyId = PolicyId.of("new:policy");
        stubPolicyEnforcer(oldPolicyId, policyGrantingRequesterThingAndPolicyAccess(oldPolicyId));
        stubPolicyEnforcer(newPolicyId, policyGrantingOtherSubjectThingAccess(newPolicyId));

        new TestKit(system) {{
            // GIVEN: the policy ID of the Thing is modified as the first command of the Thing's actors
            supervisor.tell(ModifyPolicyId.of(THING_ID, newPolicyId, headers()), getRef());
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(oldPolicyId), DittoHeaders.empty()));
            thingPersistenceActorProbe.expectMsgClass(ModifyPolicyId.class);
            thingPersistenceActorProbe.reply(ModifyPolicyIdResponse.modified(THING_ID, headers()));
            TestSetup.fishForMsgClass(this, ModifyPolicyIdResponse.class);

            // WHEN: the requester, which has no access via the new policy, reads the Thing
            supervisor.tell(getReadCommand(), getRef());

            // THEN: the policy ID is read again and the requester is authorized against the new policy and rejected
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(newPolicyId), DittoHeaders.empty()));
            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    /**
     * While a ModifyPolicyId is processed, a signal enforced concurrently (e.g. a live response which is filtered via
     * the enforcer, bypassing the supervisor's stash) retrieves the policy ID before the ModifyPolicyId is persisted.
     * This outdated policy ID must not be kept in the cache.
     */
    @Test
    public void policyIdRetrievedConcurrentlyToModifyPolicyIdIsNotKept() {
        final PolicyId oldPolicyId = PolicyId.of("old:policy");
        final PolicyId newPolicyId = PolicyId.of("new:policy");
        stubPolicyEnforcer(oldPolicyId, policyGrantingRequesterThingAndPolicyAccess(oldPolicyId));
        stubPolicyEnforcer(newPolicyId, policyGrantingOtherSubjectThingAccess(newPolicyId));

        new TestKit(system) {{
            final TestKit concurrentRequester = new TestKit(system);

            // GIVEN: a concurrently enforced signal retrieves the policy ID, the retrieval is not answered yet
            enforcerChild().tell(RetrieveThing.of(THING_ID, headers().toBuilder().channel("live").build()),
                    concurrentRequester.getRef());
            thingPersistenceActorProbe.expectMsgClass(SudoRetrieveThing.class);
            final ActorRef concurrentRetrieval = thingPersistenceActorProbe.lastSender();

            // WHEN: the policy ID of the Thing is modified
            supervisor.tell(ModifyPolicyId.of(THING_ID, newPolicyId, headers()), getRef());
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(oldPolicyId), DittoHeaders.empty()));
            thingPersistenceActorProbe.expectMsgClass(ModifyPolicyId.class);
            final ActorRef modifyPolicyIdSender = thingPersistenceActorProbe.lastSender();

            // AND: the concurrent retrieval is answered with the old policy ID before the ModifyPolicyId is persisted
            concurrentRetrieval.tell(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(oldPolicyId), DittoHeaders.empty()),
                    thingPersistenceActorProbe.ref());
            concurrentRequester.expectMsgClass(RetrieveThing.class);
            modifyPolicyIdSender.tell(ModifyPolicyIdResponse.modified(THING_ID, headers()),
                    thingPersistenceActorProbe.ref());
            TestSetup.fishForMsgClass(this, ModifyPolicyIdResponse.class);

            // THEN: a read of the requester, which has no access via the new policy, reads the policy ID again and
            // is rejected
            supervisor.tell(getReadCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(newPolicyId), DittoHeaders.empty()));
            TestSetup.fishForMsgClass(this, ThingNotAccessibleException.class);
            thingPersistenceActorProbe.expectNoMessage();
        }};
    }

    /**
     * A deleted Thing is created again with another policy. While the CreateThing is processed, a signal enforced
     * concurrently (e.g. a live response which is filtered via the enforcer, bypassing the supervisor's stash)
     * retrieves the policy ID of the deleted Thing. After the CreateThing was persisted, this policy ID must not be
     * used for enforcement.
     */
    @Test
    public void policyIdRetrievedWhileCreateThingIsProcessedIsNotKept() {
        final PolicyId deletedThingsPolicyId = PolicyId.of("deleted:policy");
        final PolicyId newPolicyId = PolicyId.of("new:policy");
        final Policy newPolicy = policyGrantingRequesterThingAndPolicyAccess(newPolicyId);
        stubPolicyEnforcer(deletedThingsPolicyId, policyGrantingOtherSubjectThingAccess(deletedThingsPolicyId));
        stubPolicyEnforcer(newPolicyId, newPolicy);

        new TestKit(system) {{
            final TestKit concurrentRequester = new TestKit(system);

            // GIVEN: a CreateThing referencing an existing policy of the requester is processed
            supervisor.tell(CreateThing.of(newThing().setPolicyId(newPolicyId).build(), null, headers()),
                    getRef());
            policiesShardRegionProbe.expectMsgClass(RetrievePolicy.class);
            final ActorRef retrievePolicySender = policiesShardRegionProbe.lastSender();

            // WHEN: meanwhile a concurrently enforced signal retrieves the policy ID of the deleted Thing
            enforcerChild().tell(RetrieveThing.of(THING_ID, headers().toBuilder().channel("live").build()),
                    concurrentRequester.getRef());
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(deletedThingsPolicyId), DittoHeaders.empty()));
            concurrentRequester.expectMsgClass(ThingNotAccessibleException.class);

            // AND: the CreateThing is persisted afterwards
            retrievePolicySender.tell(RetrievePolicyResponse.of(newPolicyId, newPolicy, headers()),
                    policiesShardRegionProbe.ref());
            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(CreateThingResponse.of(
                    newThing().setPolicyId(newPolicyId).build(), headers()));
            TestSetup.fishForMsgClass(this, CreateThingResponse.class);

            // THEN: a read of the requester reads the persisted policy ID again and is authorized by the new policy
            supervisor.tell(getReadCommand(), getRef());
            expectAndAnswerSudoRetrieveThing(SudoRetrieveThingResponse.of(
                    TestSetup.newThingWithPolicyId(newPolicyId), DittoHeaders.empty()));
            thingPersistenceActorProbe.expectMsgClass(RetrieveThing.class);
        }};
    }

    private ActorSelection enforcerChild() {
        return system.actorSelection(supervisor.path().child("en"));
    }

    private void stubPolicyEnforcer(final PolicyId policyId, final Policy policy) {
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));
    }

    private static Policy policyGrantingRequesterThingAndPolicyAccess(final PolicyId policyId) {
        return PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("requester")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
    }

    private static Policy policyGrantingOtherSubjectThingAccess(final PolicyId policyId) {
        return PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("owner")
                .setSubject(GOOGLE, "another-subject")
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
    }

    @Test
    public void testParallelEnforcementTaskScheduling() {
        final Thing thing = newThing().build();
        final PolicyId policyId = PolicyId.of(THING_ID);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        final CreatePolicyResponse createPolicyResponse = CreatePolicyResponse.of(policyId, policy, headers());
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(
                        JsonObject.newBuilder()
                                .set(Thing.JsonFields.ID, THING_ID.toString())
                                .set(Thing.JsonFields.POLICY_ID, policyId.toString())
                                .set(Thing.JsonFields.REVISION, 1L)
                                .build(),
                        headers());
        final CreateThing createThing = CreateThing.of(thing, null, headers());
        final CreateThingResponse createThingResponse = CreateThingResponse.of(thing, headers());
        final RetrieveThing retrieveThing = RetrieveThing.of(THING_ID, headers());
        final RetrieveThingResponse retrieveThingResponse =
                RetrieveThingResponse.of(THING_ID, JsonObject.empty(), headers());
        final ModifyPolicyId modifyPolicyId = ModifyPolicyId.of(THING_ID, policyId, headers());
        final ModifyPolicyIdResponse modifyPolicyIdResponse =
                ModifyPolicyIdResponse.modified(THING_ID, headers());
        final ModifyAttribute modifyAttribute =
                ModifyAttribute.of(THING_ID, JsonPointer.of("x"), JsonValue.of(5), headers());
        final ModifyAttributeResponse modifyAttributeResponse =
                ModifyAttributeResponse.created(THING_ID, JsonPointer.of("x"), JsonValue.of(5), headers());
        final RetrieveAttribute retrieveAttribute =
                RetrieveAttribute.of(THING_ID, JsonPointer.of("x"), headers());
        final RetrieveAttributeResponse retrieveAttributeResponse =
                RetrieveAttributeResponse.of(THING_ID, JsonPointer.of("x"), JsonValue.of(5), headers());

        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            // GIVEN: all commands are sent in one batch
            supervisor.tell(createThing, getRef());
            supervisor.tell(retrieveThing, getRef());
            supervisor.tell(modifyPolicyId, getRef());
            supervisor.tell(modifyAttribute, getRef());
            supervisor.tell(retrieveAttribute, getRef());

            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(createPolicyResponse);

            thingPersistenceActorProbe.expectMsgClass(CreateThing.class);
            thingPersistenceActorProbe.reply(createThingResponse);

            expectMsgClass(CreateThingResponse.class);

            // the policy ID of a CreateThing is never cached, so it is read from the persisted Thing:
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            thingPersistenceActorProbe.expectMsgClass(RetrieveThing.class);
            final ActorRef retrieveThingSender = thingPersistenceActorProbe.lastSender();
            retrieveThingSender.tell(retrieveThingResponse, ActorRef.noSender());

            expectMsgClass(RetrieveThingResponse.class);

            thingPersistenceActorProbe.expectMsgClass(ModifyPolicyId.class);
            final ActorRef modifyPolicyIdSender = thingPersistenceActorProbe.lastSender();
            modifyPolicyIdSender.tell(modifyPolicyIdResponse, ActorRef.noSender());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);
            expectMsgClass(ModifyPolicyIdResponse.class);

            thingPersistenceActorProbe.expectMsgClass(ModifyAttribute.class);
            final ActorRef modifyAttributeSender = thingPersistenceActorProbe.lastSender();
            modifyAttributeSender.tell(modifyAttributeResponse, ActorRef.noSender());

            expectMsgClass(ModifyAttributeResponse.class);

            thingPersistenceActorProbe.expectMsgClass(RetrieveAttribute.class);
            final ActorRef retrieveAttributeSender = thingPersistenceActorProbe.lastSender();
            retrieveAttributeSender.tell(retrieveAttributeResponse, ActorRef.noSender());

            expectMsgClass(RetrieveAttributeResponse.class);
        }};
    }

    @Test
    public void acceptCreateByInlinePolicyWithDifferentId() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setRevision(1)
                .build();
        final Thing thing = newThing().build();
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, policy.toJson(), headers());
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            policiesShardRegionProbe.reply(CreatePolicyResponse.of(policyId, policy, headers()));

            final CreateThing expectedCreateThing = addReadSubjectHeader(
                    CreateThing.of(thing.setPolicyId(policyId), policy.toJson(), null, headers()));
            thingPersistenceActorProbe.expectMsg(expectedCreateThing);
            final CreateThingResponse createThingResponse = CreateThingResponse.of(thing, headers());
            thingPersistenceActorProbe.reply(createThingResponse);

            final CreateThingResponse expectedCreateThingResponse = expectMsgClass(CreateThingResponse.class);
            assertThat(expectedCreateThingResponse.getThingCreated().orElse(null)).isEqualTo(thing);
        }};
    }

    @Test
    public void testCreateByCopyFromPolicyWithAllowPolicyLockout() {
        testCreateByCopyFromPolicy(headers().toBuilder().allowPolicyLockout(true).build(), false,
                CreateThingResponse.class);
    }

    @Test
    public void testCreateByCopyFromPolicyWithPolicyLockout() {
        testCreateByCopyFromPolicy(headers(), true, ThingNotCreatableException.class);
    }

    @Test
    public void testCreateByCopyFromPolicyWithIfNoneMatch() {
        // the "if-none-match" headers must be removed when retrieving the policy to copy
        // if they are not removed, a PolicyPreconditionNotModifiedException would be returned
        testCreateByCopyFromPolicy(headers().toBuilder()
                        .allowPolicyLockout(true)
                        .ifNoneMatch(EntityTagMatchers.fromList(Collections.singletonList(EntityTagMatcher.asterisk())))
                        .build(),
                false, CreateThingResponse.class);
    }

    private void testCreateByCopyFromPolicy(final DittoHeaders dittoHeaders, final boolean lockoutExpected,
            final Class<?> expectedResponseClass) {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                // authorized subject has WRITE on thing:/ resource
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .forLabel("admin")
                .setSubject(GOOGLE, "admin")
                // some other subject has WRITE on policy:/ resource
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setRevision(1)
                .build();
        final Thing thing = newThing().build();

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, null, policyId.toString(), dittoHeaders);
            supervisor.tell(createThing, getRef());

            // retrieve looks up the policy to copy:
            final RetrievePolicy retrievePolicy = policiesShardRegionProbe.expectMsgClass(RetrievePolicy.class);
            assertThat(retrievePolicy.getDittoHeaders().getIfMatch()).isEmpty();
            assertThat(retrievePolicy.getDittoHeaders().getIfNoneMatch()).isEmpty();
            policiesShardRegionProbe.reply(RetrievePolicyResponse.of(policyId, policy,
                    retrievePolicy.getDittoHeaders()));

            final CreatePolicy createPolicy = policiesShardRegionProbe.expectMsgClass(CreatePolicy.class);
            final PolicyId newPolicyId = createPolicy.getEntityId();

            if (lockoutExpected) {
                // this logic is done in PolicyCommandEnforcement which is in policies-service - simulate it here:
                policiesShardRegionProbe.reply(PolicyNotAccessibleException.newBuilder(newPolicyId)
                        .dittoHeaders(dittoHeaders)
                        .build());
            } else {
                final Policy policyWithNewId = policy.toBuilder().setId(newPolicyId).build();
                when(policyEnforcerProvider.getPolicyEnforcer(newPolicyId))
                        .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policyWithNewId))));
                // after that, a copy of the policy is created:
                policiesShardRegionProbe.reply(
                        CreatePolicyResponse.of(newPolicyId, policyWithNewId, headers())
                );
            }

            if (lockoutExpected) {
                expectMsgClass(expectedResponseClass);
            } else {
                final Thing thingWithNewPolicyId = thing.setPolicyId(newPolicyId);
                final CreateThing expectedCreateThing = addReadSubjectHeader(
                        CreateThing.of(thingWithNewPolicyId, null, policyId.toString(), dittoHeaders));
                thingPersistenceActorProbe.expectMsg(expectedCreateThing);

                final CreateThingResponse createThingResponse = CreateThingResponse.of(thingWithNewPolicyId, headers());
                thingPersistenceActorProbe.reply(createThingResponse);

                expectMsg(createThingResponse);
            }
        }};
    }

    @Test
    public void rejectCreateByInlinePolicyWithInvalidId() {
        final PolicyId policyId = PolicyId.of(THING_ID);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .build();
        final JsonObject invalidPolicyJson = policy.toJson()
                .setValue("policyId", "invalid-policy-id");
        final Thing thing = newThing().build();

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, invalidPolicyJson, headers());
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectNoMessage();
            thingPersistenceActorProbe.expectNoMessage();

            expectMsgClass(PolicyIdInvalidException.class);
        }};
    }

    @Test
    public void rejectCreateByInvalidPolicy() {
        final PolicyId policyId = PolicyId.of(THING_ID);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE))
                .setModified(Instant.now())
                .build();
        final JsonObject invalidPolicyJson = policy.toJson()
                .setValue("_modified", "invalid-timestamp");
        final Thing thing = newThing().build();

        new TestKit(system) {{
            final CreateThing createThing = CreateThing.of(thing, invalidPolicyJson, headers());
            supervisor.tell(createThing, getRef());

            policiesShardRegionProbe.expectNoMessage();
            thingPersistenceActorProbe.expectNoMessage();

            expectMsgClass(PolicyInvalidException.class);
        }};
    }

    @Test
    public void rejectModifyWithConditionAndNoReadPermissionForAttributes() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final JsonObject thingWithPolicy = newThingWithAttributeWithPolicyId(policyId);
        final JsonPointer attributePointer = JsonPointer.of("/attributes/testAttr");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .setRevokedPermissions(PoliciesResourceType.thingResource(attributePointer),
                        Permissions.newInstance(Permission.READ))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final DittoHeaders dittoHeaders = headers().toBuilder()
                    .condition("eq(attributes/testAttr,\"testString\")")
                    .build();
            final ThingCommand<?> modifyCommand = getModifyCommand(dittoHeaders);
            supervisor.tell(modifyCommand, getRef());

            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            thingPersistenceActorProbe.expectNoMessage();

            expectMsgClass(ThingConditionFailedException.class);
        }};
    }

    @Test
    public void testModifyWithInvalidCondition() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final JsonObject thingWithPolicy = TestSetup.newThingWithPolicyId(policyId);
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        final SudoRetrieveThingResponse sudoRetrieveThingResponse =
                SudoRetrieveThingResponse.of(thingWithPolicy, DittoHeaders.empty());
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));

        new TestKit(system) {{
            final DittoHeaders dittoHeaders = headers().toBuilder()
                    .condition("eq(attributes//testAttr,\"testString\")")
                    .build();

            final ThingCommand<?> modifyCommand = getModifyCommand(dittoHeaders);
            supervisor.tell(modifyCommand, getRef());
            expectAndAnswerSudoRetrieveThing(sudoRetrieveThingResponse);

            thingPersistenceActorProbe.expectNoMessage();

            final ThingConditionInvalidException thingConditionInvalidException =
                    expectMsgClass(ThingConditionInvalidException.class);
            assertThat(thingConditionInvalidException.getErrorCode()).isEqualTo(
                    ThingConditionInvalidException.ERROR_CODE);
            assertThat(thingConditionInvalidException.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        }};
    }

    @SuppressWarnings("unchecked")
    private <C extends ThingCommand<?>> C addReadSubjectHeader(final C command, final SubjectId... subjectIds) {
        return (C) command.setDittoHeaders(command.getDittoHeaders().toBuilder()
                .readGrantedSubjects(Stream.of(subjectIds)
                        .map(AuthorizationSubject::newInstance)
                        .toList()
                )
                .build()
        );
    }

    private static Policy provideDefaultImplicitPolicy(final CharSequence policyId) {
        return PoliciesModelFactory.newPolicyBuilder(PolicyId.of(policyId))
                .forLabel("DEFAULT")
                .setSubject(Subject.newInstance(SubjectId.newInstance(TestSetup.SUBJECT.getId())))
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE, Permission.READ))
                .setGrantedPermissions(PoliciesResourceType.policyResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE, Permission.READ))
                .setGrantedPermissions(PoliciesResourceType.messageResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.WRITE, Permission.READ))
                .setRevision(1)
                .build();
    }

    private DittoHeaders headers() {
        return DittoHeaders.newBuilder()
                .authorizationContext(AuthorizationContext.newInstance(DittoAuthorizationContextType.UNSPECIFIED,
                        TestSetup.SUBJECT,
                        AuthorizationSubject.newInstance(String.format("%s:%s", GOOGLE, TestSetup.SUBJECT_ID))))
                .putHeader(DittoHeaderDefinition.ORIGINATOR.getKey(), TestSetup.SUBJECT.getId())
                .correlationId(testName.getMethodName())
                .schemaVersion(JsonSchemaVersion.V_2)
                .build();
    }

    private static ThingBuilder.FromScratch newThing() {
        return ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setRevision(1L);
    }

    private static JsonObject newThingWithAttributeWithPolicyId(final CharSequence policyId) {
        return ThingsModelFactory.newThingBuilder()
                .setId(THING_ID)
                .setAttribute(JsonPointer.of("/testAttr"), JsonValue.of("testString"))
                .setRevision(1L)
                .setPolicyId(PolicyId.of(policyId))
                .build()
                .toJson(V_2, FieldType.all());
    }

    private ThingCommand<?> getReadCommand() {
        return RetrieveThing.of(THING_ID, headers());
    }

    private ThingCommand<?> getModifyCommand() {
        return getModifyCommand(headers());
    }

    private static ThingCommand<?> getModifyCommand(final DittoHeaders dittoHeaders) {
        return ModifyFeature.of(THING_ID, Feature.newBuilder().withId("x").build(), dittoHeaders);
    }

    private static MergeThing getMergeAttributesCommand(final DittoHeaders dittoHeaders) {
        return MergeThing.withAttributes(THING_ID,
                Attributes.newBuilder().set("type", "PENTEST_PROBE").build(),
                dittoHeaders);
    }

    private RetrieveThing getRetrieveThing(final Consumer<DittoHeadersBuilder<?, ?>> headerModifier) {
        final DittoHeadersBuilder<?, ?> builder = headers().toBuilder();
        headerModifier.accept(builder);
        return RetrieveThing.of(THING_ID, builder.build());
    }

    private PolicyId mockReadWritePolicy() {
        final PolicyId policyId = PolicyId.of("policy:id");
        final Policy policy = PoliciesModelFactory.newPolicyBuilder(policyId)
                .setRevision(1L)
                .forLabel("authorize-self")
                .setSubject(GOOGLE, TestSetup.SUBJECT_ID)
                .setGrantedPermissions(PoliciesResourceType.thingResource(JsonPointer.empty()),
                        Permissions.newInstance(Permission.READ, Permission.WRITE))
                .build();
        when(policyEnforcerProvider.getPolicyEnforcer(policyId))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(PolicyEnforcer.of(policy))));
        return policyId;
    }

    private DittoHeaders fireAndForgetHeaders(final boolean replySignalAccepted) {
        final DittoHeadersBuilder<?, ?> builder = headers().toBuilder().responseRequired(false);
        if (replySignalAccepted) {
            builder.putHeader(DittoHeaderDefinition.REPLY_SIGNAL_ACCEPTED.getKey(), Boolean.TRUE.toString());
        }
        return builder.build();
    }

}
