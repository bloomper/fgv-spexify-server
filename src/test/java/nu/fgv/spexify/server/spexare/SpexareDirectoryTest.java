/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nu.fgv.spexify.server.spexare;

import nu.fgv.spexify.server.TestClock;
import nu.fgv.spexify.server.catalog.TrackRepository;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.client.ClientGraphQlResponse;
import org.springframework.graphql.client.HttpSyncGraphQlClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static nu.fgv.spexify.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spexare's names from Spexregister, every credited one asked for at once and kept for a while.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class SpexareDirectoryTest {

    private final TestClock clock = new TestClock(Instant.parse("2026-12-14T10:00:00Z"));
    private final HttpSyncGraphQlClient client = mock(HttpSyncGraphQlClient.class, RETURNS_DEEP_STUBS);
    private final TrackRepository trackRepository = mock(TrackRepository.class);
    private final SpexareDirectory directory = new SpexareDirectory(client, trackRepository, clock);

    private void answers(final SpexareDirectory.Node... nodes) {
        final ClientGraphQlResponse response = mock(ClientGraphQlResponse.class, RETURNS_DEEP_STUBS);

        when(response.isValid()).thenReturn(true);
        when(response.getErrors()).thenReturn(List.of());
        when(response.field("mediaSpexare").toEntityList(SpexareDirectory.Node.class)).thenReturn(List.of(nodes));
        when(client.document(anyString()).variable(anyString(), any()).executeSync()).thenReturn(response);
    }

    @Test
    void everyCreditedSpexareIsAskedForAtOnceAndKeptForTenMinutes() {
        when(trackRepository.findCreditedSpexareIds()).thenReturn(List.of(uuid(1), uuid(2)));
        answers(new SpexareDirectory.Node(uuid(1), "Basen", null, "Bertil", "Basson"));

        assertThat(directory.names(List.of(uuid(1)))).containsEntry(uuid(1), "Bertil ”Basen” Basson");
        // The other was asked for too, and is not published
        assertThat(directory.names(List.of(uuid(2)))).isEmpty();
        assertThat(directory.answered(List.of(uuid(1), uuid(2)))).isTrue();
        assertThat(directory.answered(List.of(uuid(3)))).isFalse();
        verify(client.document(anyString()).variable(anyString(), any()), times(1)).executeSync();

        clock.advance(Duration.ofMinutes(11));
        directory.names(List.of(uuid(1)));
        verify(client.document(anyString()).variable(anyString(), any()), times(2)).executeSync();
    }

    @Test
    void whenSpexregisterFailsTheLastAnswerIsUsedUntilItIsTooOld() {
        when(trackRepository.findCreditedSpexareIds()).thenReturn(List.of(uuid(1)));
        answers(new SpexareDirectory.Node(uuid(1), null, "Anna Andersson", null, null));
        directory.names(List.of(uuid(1)));

        when(client.document(anyString()).variable(anyString(), any()).executeSync()).thenThrow(new IllegalStateException("timed out"));
        clock.advance(Duration.ofMinutes(5));
        // A new spexare makes it ask; the failure keeps what it had
        assertThat(directory.names(List.of(uuid(1), uuid(9)))).containsOnlyKeys(uuid(1));
        assertThat(directory.answered(List.of(uuid(9)))).isFalse();

        clock.advance(Duration.ofMinutes(6));
        assertThat(directory.names(List.of(uuid(1)))).isEmpty();
        assertThat(directory.search("anna")).isEmpty();
    }

    @Test
    void withoutSpexregisterNothingIsAsked() {
        final SpexareDirectory none = new SpexareDirectory(null, trackRepository, clock);

        assertThat(none.names(List.of(uuid(1)))).isEmpty();
        assertThat(none.search("bertil")).isEmpty();
        assertThat(none.answered(List.of(uuid(1)))).isFalse();
    }
}
