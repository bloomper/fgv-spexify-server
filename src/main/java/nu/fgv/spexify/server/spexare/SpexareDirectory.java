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

import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexify.server.catalog.TrackRepository;
import nu.fgv.spexify.server.config.SpexipediaClientConfig;
import nu.fgv.spexify.server.config.SpexregisterProperties;
import nu.fgv.spexify.server.spex.SpexareName;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.graphql.client.ClientGraphQlResponse;
import org.springframework.graphql.client.HttpSyncGraphQlClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.springframework.security.oauth2.client.web.client.RequestAttributeClientRegistrationIdResolver.clientRegistrationId;

/**
 * Published spexare in Spexregister (role {@code MEDIA}), for the people tracks credit: their names by id, and
 * searching them by name for editors to pick. A name is shown as Spexipedia shows it ({@link SpexareName}) and never
 * stored. Like {@code NumberCredits}, every spexare a track credits is asked for at once, so that a list of tracks
 * costs one question, and the answer is kept for at most ten minutes; when Spexregister cannot be reached, the last
 * answer is used until it is too old, and then credited spexare are unnamed. A spexare who is not published has no
 * name either. After a failure Spexregister is left alone for a while, so that during an outage one request waits for
 * the timeout, not every one.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Component
public class SpexareDirectory {

    static final Duration MAX_AGE = Duration.ofMinutes(10);
    static final Duration QUIET_AFTER_FAILURE = Duration.ofSeconds(30);
    static final int MAX_IDS = 2_000;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    static final String BY_IDS = """
            query MediaSpexare($ids: [ID!]!) {
                mediaSpexare(ids: $ids) { id nickname name firstName lastName }
            }""";
    static final String SEARCH = """
            query MediaSpexareSearch($q: String!) {
                mediaSpexareSearch(q: $q) { id nickname name firstName lastName }
            }""";

    private final @Nullable HttpSyncGraphQlClient graphQlClient;
    private final TrackRepository trackRepository;
    private final Clock clock;
    private Map<UUID, String> names = Map.of();
    private Set<UUID> asked = Set.of();
    private Instant fetchedAt = Instant.EPOCH;
    private Instant quietUntil = Instant.EPOCH;

    @Autowired
    public SpexareDirectory(final SpexregisterProperties properties, final OAuth2AuthorizedClientManager serviceAuthorizedClientManager,
                            final TrackRepository trackRepository, final Clock clock) {
        this(StringUtils.hasText(properties.graphqlUrl())
                ? HttpSyncGraphQlClient.builder(RestClient.builder()
                        .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(HttpClientSettings.defaults()
                                .withConnectTimeout(CONNECT_TIMEOUT)
                                .withReadTimeout(READ_TIMEOUT)))
                        .requestInterceptor(new OAuth2ClientHttpRequestInterceptor(serviceAuthorizedClientManager))
                        .defaultRequest(request -> request.attributes(clientRegistrationId(SpexipediaClientConfig.REGISTRATION_ID)))
                        .build()).url(properties.graphqlUrl()).build()
                : null, trackRepository, clock);
    }

    SpexareDirectory(final @Nullable HttpSyncGraphQlClient graphQlClient, final TrackRepository trackRepository, final Clock clock) {
        this.graphQlClient = graphQlClient;
        this.trackRepository = trackRepository;
        this.clock = clock;
    }

    private static @Nullable SpexareDto toDto(final @Nullable Node node) {
        if (node == null || node.id() == null) {
            return null;
        }

        final String label = SpexareName.label(node.name(), node.firstName(), node.lastName(), node.nickname());

        return label == null ? null : new SpexareDto(node.id(), label);
    }

    /**
     * The names of the published spexare among the ids, asking Spexregister for every spexare tracks credit when the
     * answer is old or lacks one of them. A spexare who is not published, or whose name is unknown, is left out.
     */
    public synchronized Map<UUID, String> names(final Collection<UUID> ids) {
        final Instant now = clock.instant();
        final boolean old = Duration.between(fetchedAt, now).compareTo(MAX_AGE) > 0;

        if ((old || !asked.containsAll(ids)) && graphQlClient != null && !now.isBefore(quietUntil)) {
            final Set<UUID> wanted = new HashSet<>(trackRepository.findCreditedSpexareIds());

            wanted.addAll(ids);
            try {
                final Map<UUID, String> fetched = new HashMap<>();
                final List<UUID> all = List.copyOf(wanted);

                for (int from = 0; from < all.size(); from += MAX_IDS) {
                    for (final Node node : ask(BY_IDS, "ids", all.subList(from, Math.min(all.size(), from + MAX_IDS)), "mediaSpexare")) {
                        final SpexareDto spexare = toDto(node);

                        if (spexare != null) {
                            fetched.put(spexare.id(), spexare.name());
                        }
                    }
                }
                names = Map.copyOf(fetched);
                asked = Set.copyOf(wanted);
                fetchedAt = now;
            } catch (final RuntimeException e) {
                log.warn("Could not ask Spexregister for the names of {} spexare: {}", wanted.size(), e.getMessage());
                quietUntil = now.plus(QUIET_AFTER_FAILURE);
                if (old) {
                    names = Map.of();
                    asked = Set.of();
                    fetchedAt = Instant.EPOCH;
                }
            }
        }

        final Map<UUID, String> result = new HashMap<>();

        ids.forEach(id -> {
            final String name = names.get(id);

            if (name != null) {
                result.put(id, name);
            }
        });
        return result;
    }

    /**
     * Whether Spexregister has answered for every one of the ids, so that a spexare among them without a name is not
     * published rather than unknown.
     */
    public synchronized boolean answered(final Collection<UUID> ids) {
        return Duration.between(fetchedAt, clock.instant()).compareTo(MAX_AGE) <= 0 && asked.containsAll(ids);
    }

    /**
     * Published spexare whose name or nickname contains every word, by surname; empty when Spexregister cannot be
     * reached.
     */
    public List<SpexareDto> search(final String q) {
        if (graphQlClient == null || q.strip().length() < 2) {
            return List.of();
        }
        synchronized (this) {
            if (clock.instant().isBefore(quietUntil)) {
                return List.of();
            }
        }
        try {
            return ask(SEARCH, "q", q.strip(), "mediaSpexareSearch").stream().map(SpexareDirectory::toDto).filter(Objects::nonNull).toList();
        } catch (final RuntimeException e) {
            log.warn("Could not search Spexregister for spexare: {}", e.getMessage());
            synchronized (this) {
                quietUntil = clock.instant().plus(QUIET_AFTER_FAILURE);
            }
            return List.of();
        }
    }

    private List<Node> ask(final String document, final String variable, final Object value, final String field) {
        final ClientGraphQlResponse response = Objects.requireNonNull(graphQlClient).document(document).variable(variable, value).executeSync();

        if (!response.isValid() || !response.getErrors().isEmpty()) {
            throw new IllegalStateException("Spexregister answered " + field + " with errors: " + response.getErrors());
        }
        return response.field(field).toEntityList(Node.class);
    }

    /**
     * A published spexare: their id and name as shown, nicknames between ”.
     */
    public record SpexareDto(UUID id, String name) {
    }

    record Node(@Nullable UUID id, @Nullable String nickname, @Nullable String name, @Nullable String firstName,
                @Nullable String lastName) {
    }
}
