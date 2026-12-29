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

package nu.fgv.spexify.server.maintenance;

import nu.fgv.spexify.server.AbstractIntegrationTest;
import nu.fgv.spexify.server.navidrome.NavidromeClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retention (product spec 7): a user not seen for 36 months is deleted with their app passwords, and from Navidrome
 * with their playlists.
 */
class RetentionIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MaintenanceJobs jobs;
    @Value("${spexify.navidrome.url}")
    private String navidromeUrl;
    @Value("${spexify.navidrome.system-user}")
    private String systemUser;

    @Test
    void aUserNotSeenFor36MonthsIsDeletedHereAndInNavidrome() throws Exception {
        final var created = graphQl(LISTENER).document("mutation { appPasswordCreate(name: \"Telefon\") { username password } }").execute();
        final String username = created.path("appPasswordCreate.username").entity(String.class).get();
        final String password = created.path("appPasswordCreate.password").entity(String.class).get();

        assertThat(subsonic("createPlaylist", username, password, Map.of("name", "Favoriter")).path("status").asString()).isEqualTo("ok");
        final String navidromeUsername = jdbcClient.sql("SELECT navidrome_username FROM app_user WHERE username = :u").param("u", username).query(String.class).single();

        graphQl(ADMIN).document("{ me { username } }").execute().path("me.username").hasValue();
        jdbcClient.sql("UPDATE app_user SET last_seen_at = :t WHERE username = :u")
                .param("t", Timestamp.from(Instant.now().atOffset(ZoneOffset.UTC).minusMonths(37).toInstant()))
                .param("u", username)
                .update();
        assertThat(navidromeUsers()).contains(navidromeUsername);

        assertThat(jobs.run(MaintenanceJob.RETENTION)).isTrue();
        assertThat(jobs.lastRun(MaintenanceJob.RETENTION)).hasValueSatisfying(run -> assertThat(run.succeeded()).isTrue());

        assertThat(jdbcClient.sql("SELECT username FROM app_user").query(String.class).list()).doesNotContain(username).contains(ADMIN);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM app_password").query(Long.class).single()).isZero();
        assertThat(navidromeUsers()).doesNotContain(navidromeUsername);
        assertThat(subsonic("ping", username, password, Map.of()).path("error").path("code").asInt()).isEqualTo(40);
    }

    private List<String> navidromeUsers() throws Exception {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(navidromeUrl + "/api/user"))
                .header(NavidromeClient.USER_HEADER, systemUser)
                .GET()
                .build();

        try (HttpClient client = HttpClient.newHttpClient()) {
            final List<String> names = new ArrayList<>();

            for (final JsonNode user : JSON.readTree(client.send(request, HttpResponse.BodyHandlers.ofString()).body())) {
                names.add(user.path("userName").asString());
            }
            return names;
        }
    }

    private JsonNode subsonic(final String endpoint, final String username, final String password, final Map<String, String> parameters) {
        final StringBuilder query = new StringBuilder("u={u}&p={p}&v=1.16.1&c=test&f=json");
        final Map<String, String> variables = new java.util.HashMap<>(Map.of("u", username, "p", password));

        parameters.forEach((key, value) -> {
            query.append('&').append(key).append("={").append(key).append('}');
            variables.put(key, value);
        });

        return JSON.readTree(http().get().uri("/rest/" + endpoint + ".view?" + query, variables).retrieve().body(String.class))
                .path("subsonic-response");
    }
}
