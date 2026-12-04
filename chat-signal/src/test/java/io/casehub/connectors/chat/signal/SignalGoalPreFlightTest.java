/*
 * Copyright 2026-Present The Case Hub Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.casehub.connectors.chat.signal;

import io.casehub.desiredstate.goal.GoalDefinition;
import io.casehub.desiredstate.goal.GoalPlanner;
import io.casehub.desiredstate.goal.InMemoryGoalRegistry;
import io.casehub.desiredstate.goal.ResolutionCandidate;
import io.casehub.desiredstate.goal.ResolvedGoalGraph;
import io.casehub.desiredstate.goal.playbook.GoalPreFlightAdapter;
import io.casehub.desiredstate.goal.playbook.PreFlightSequence;
import io.casehub.desiredstate.goal.playbook.PreFlightStep;
import io.casehub.desiredstate.goal.resolver.GoalResolver;
import io.casehub.desiredstate.goal.yaml.GoalYamlParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SignalGoalPreFlightTest {

    private final GoalYamlParser parser = new GoalYamlParser();
    private final GoalPlanner planner = new GoalResolver();
    private final GoalPreFlightAdapter adapter = new GoalPreFlightAdapter();
    private InMemoryGoalRegistry registry;

    @BeforeEach
    void loadSignalGoals() throws IOException {
        registry = new InMemoryGoalRegistry();
        String[] goalFiles = {
                "signal-cli-installed.yaml",
                "signal-cli-running.yaml",
                "sms-receive.yaml",
                "signal-registered.yaml",
                "signal-phone-manual.yaml",
                "signal-phone-from-provider.yaml"
        };
        for (String file : goalFiles) {
            try (InputStream in = getClass().getClassLoader()
                    .getResourceAsStream("META-INF/desiredstate/goals/" + file)) {
                assertThat(in).as("Goal file %s must be on classpath", file).isNotNull();
                registry.register(parser.parse(in).goal());
            }
        }
    }

    @Test
    void allSixGoalsDiscoveredFromClasspath() {
        assertThat(registry.resolve("signal-cli-installed")).isPresent();
        assertThat(registry.resolve("signal-cli-running")).isPresent();
        assertThat(registry.resolve("sms-receive")).isPresent();
        assertThat(registry.resolve("signal-registered")).isPresent();
        assertThat(registry.resolve("signal-phone-manual")).isPresent();
        assertThat(registry.resolve("signal-phone-from-provider")).isPresent();
    }

    @Test
    void backwardChainingResolvesFullDependencyChain() {
        ResolvedGoalGraph graph = planner.plan("signal-registered", registry, goal -> false);

        List<String> names = graph.goals().stream()
                .map(g -> g.name())
                .toList();
        assertThat(names).contains(
                "signal-cli-installed",
                "signal-cli-running",
                "signal-registered");
        assertThat(names).containsAnyOf("signal-phone-manual", "signal-phone-from-provider");
    }

    @Test
    void dependencyOrderRespected() {
        ResolvedGoalGraph graph = planner.plan("signal-registered", registry, goal -> false);

        List<String> names = graph.goals().stream()
                .map(g -> g.name())
                .toList();
        assertThat(names.indexOf("signal-cli-installed"))
                .isLessThan(names.indexOf("signal-cli-running"));
        assertThat(names.indexOf("signal-cli-running"))
                .isLessThan(names.indexOf("signal-registered"));
        assertThat(names.indexOf("sms-receive"))
                .isLessThan(names.indexOf("signal-registered"));
    }

    @Test
    void preFlightAdapterProducesCorrectStepSequence() {
        ResolvedGoalGraph graph = planner.plan("signal-registered", registry, goal -> false);
        PreFlightSequence sequence = adapter.adapt(graph);

        assertThat(sequence.isEmpty()).isFalse();

        List<String> stepTypes = sequence.steps().stream()
                .map(PreFlightStep::stepType)
                .toList();
        assertThat(stepTypes).contains("process");
    }

    @Test
    void satisfiedGoalsPrunedFromSequence() {
        ResolvedGoalGraph graph = planner.plan("signal-registered", registry,
                goal -> "signal-cli-installed".equals(goal.name()));
        PreFlightSequence sequence = adapter.adapt(graph);

        List<String> goalNames = sequence.steps().stream()
                .map(PreFlightStep::goalName)
                .distinct()
                .toList();
        assertThat(goalNames).doesNotContain("signal-cli-installed");
        assertThat(goalNames).contains("signal-cli-running", "signal-registered");
    }

    @Test
    void goalDefinitionsHaveConditionProbes() {
        GoalDefinition installed = registry.resolve("signal-cli-installed").orElseThrow();
        assertThat(installed.satisfiedWhen()).isNotEmpty();
        assertThat(installed.satisfiedWhen().get(0).stepType()).isEqualTo("command-check");

        GoalDefinition running = registry.resolve("signal-cli-running").orElseThrow();
        assertThat(running.satisfiedWhen()).isNotEmpty();
        assertThat(running.satisfiedWhen().get(0).stepType()).isEqualTo("health-check");

        GoalDefinition sms = registry.resolve("sms-receive").orElseThrow();
        assertThat(sms.satisfiedWhen()).isNotEmpty();
        assertThat(sms.satisfiedWhen().get(0).stepType()).isEqualTo("capability-check");
    }

    @Test
    void existingConnectorManifestUnaffected() throws IOException {
        try (InputStream in = getClass().getClassLoader()
                .getResourceAsStream("META-INF/connector-manifest.yaml")) {
            assertThat(in).as("connector-manifest.yaml still on classpath").isNotNull();
        }
    }

    @Nested
    class ResolutionCandidates {

        @Test
        void signalNumberResolutionWithoutSmsProvider() {
            List<ResolutionCandidate> candidates = registry.resolutionCandidates(
                    "signal-number", goal -> false);

            assertThat(candidates).hasSize(2);

            ResolutionCandidate manual = candidates.stream()
                                                   .filter(c -> c.goal().name().equals("signal-phone-manual"))
                                                   .findFirst().orElseThrow();
            assertThat(manual.available()).isTrue();
            assertThat(manual.unmetRequires()).isEmpty();

            ResolutionCandidate fromProvider = candidates.stream()
                                                         .filter(c -> c.goal().name().equals("signal-phone-from-provider"))
                                                         .findFirst().orElseThrow();
            assertThat(fromProvider.available()).isFalse();
            assertThat(fromProvider.unmetRequires()).containsExactly("sms/receive");
        }

        @Test
        void signalNumberResolutionWithSmsProviderAvailable() {
            List<ResolutionCandidate> candidates = registry.resolutionCandidates(
                    "signal-number",
                    goal -> "sms-receive".equals(goal.name()));

            assertThat(candidates).hasSize(2);
            assertThat(candidates).allMatch(ResolutionCandidate::available);
        }

        @Test
        void manualEntryHigherPriorityThanProvider() {
            List<ResolutionCandidate> candidates = registry.resolutionCandidates(
                    "signal-number", goal -> false);

            assertThat(candidates.get(0).goal().name()).isEqualTo("signal-phone-manual");
            assertThat(candidates.get(1).goal().name()).isEqualTo("signal-phone-from-provider");
        }

        @Test
        void registeredGoalRequiresSignalNumberCapability() {
            GoalDefinition registered = registry.resolve("signal-registered").orElseThrow();
            assertThat(registered.requires()).anyMatch(req ->
                                                               req instanceof io.casehub.desiredstate.goal.GoalRequirement.Capability cap
                                                               && "signal-number".equals(cap.name()));
        }
    }
}
