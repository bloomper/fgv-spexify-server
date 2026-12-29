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

package nu.fgv.spexify.server.navidrome;

import nu.fgv.spexify.server.AbstractIntegrationTest;
import nu.fgv.spexify.server.maintenance.MaintenanceJob;
import nu.fgv.spexify.server.maintenance.MaintenanceJobs;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An account whose address, and so username, changes in Keycloak: what the user has in Navidrome stays theirs, their
 * apps go on working, and whoever gets the address after them gets nothing of theirs.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class ChangedAddressIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    private Path folder;
    @Autowired
    private MaintenanceJobs jobs;

    private String old;
    private String changed;
    private String first;
    private String second;

    /**
     * Published songs in Navidrome, and an account of this test's own.
     */
    @BeforeEach
    void publish() throws Exception {
        final String key = UUID.randomUUID().toString();

        old = "gammal-" + key + DOMAIN;
        changed = "ny-" + key + DOMAIN;
        createSpexifyUser(old);

        final String albumId = graphQl(EDITOR).document("mutation { albumCreate(input: {title: \"Nobel\"}) { id } }").execute()
                .path("albumCreate.id").entity(String.class).get();

        for (int seconds = 1; seconds <= 2; seconds++) {
            graphQl(EDITOR).document("mutation($album: ID!, $upload: String!) { trackCreate(albumId: $album, uploadId: $upload) { id } }")
                    .variables(Map.of("album", albumId, "upload", upload(EDITOR, flac(folder, seconds)))).execute().errors().verify();
        }
        graphQl(EDITOR).document("mutation($id: ID!) { albumPublish(id: $id, published: true) { id } }").variable("id", albumId).execute().errors().verify();

        final Instant deadline = Instant.now().plus(Duration.ofSeconds(120));
        List<String> ids = List.of();

        // Navidrome scans, then Spexify matches its songs to the tracks
        while (ids.size() < 2 && Instant.now().isBefore(deadline)) {
            Thread.sleep(500);
            ids = jdbcClient.sql("SELECT navidrome_id FROM track WHERE navidrome_id IS NOT NULL ORDER BY track_number").query(String.class).list();
        }
        assertThat(ids).as("Navidrome's ids of the published tracks").hasSize(2);
        first = ids.getFirst();
        second = ids.getLast();
    }

    private JsonNode web(final String user, final String endpoint, final String... parameters) {
        return call(endpoint, Map.of(), token(user), parameters);
    }

    private JsonNode app(final String username, final String password, final String endpoint, final String... parameters) {
        return call(endpoint, Map.of("u", username, "p", password), null, parameters);
    }

    private JsonNode call(final String endpoint, final Map<String, String> login, final @Nullable String token, final String... parameters) {
        final StringBuilder query = new StringBuilder("v=1.16.1&c=test&f=json");
        final List<String> values = new ArrayList<>();

        login.forEach((key, value) -> {
            query.append('&').append(key).append("={v").append(values.size()).append('}');
            values.add(value);
        });
        for (int i = 0; i < parameters.length; i += 2) {
            query.append('&').append(parameters[i]).append("={v").append(values.size()).append('}');
            values.add(parameters[i + 1]);
        }
        return JSON.readTree(http().get().uri("/rest/" + endpoint + ".view?" + query, values.toArray())
                .headers(headers -> {
                    if (token != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, token);
                    }
                })
                .retrieve().body(String.class)).path("subsonic-response");
    }

    private static void ok(final JsonNode answer) {
        assertThat(answer.path("status").asString()).as(answer.toString()).isEqualTo("ok");
    }

    private String appPassword(final String user) {
        return graphQl(user).document("mutation { appPasswordCreate(name: \"Telefon\") { password } }").execute()
                .path("appPasswordCreate.password").entity(String.class).get();
    }

    private String apiKey(final String user) {
        return graphQl(user).document("mutation { apiKeyCreate(name: \"Feishin\") { key } }").execute()
                .path("apiKeyCreate.key").entity(String.class).get();
    }

    private String me(final String user) {
        return graphQl(user).document("{ me { username } }").execute().path("me.username").entity(String.class).get();
    }

    private String navidromeUsername(final String username) {
        return jdbcClient.sql("SELECT navidrome_username FROM app_user WHERE username = ?").param(username).query(String.class).single();
    }

    /**
     * A like, a rating, a play, a playlist of both songs, the second first, and a play queue.
     */
    private void listen(final String user) {
        ok(web(user, "star", "id", first));
        ok(web(user, "setRating", "id", second, "rating", "4"));
        ok(web(user, "scrobble", "id", first, "submission", "true"));
        ok(web(user, "createPlaylist", "name", "Favoriter", "songId", first, "songId", second));

        final String playlist = web(user, "getPlaylists").path("playlists").path("playlist").get(0).path("id").asString();

        // The web's way to put a playlist in another order
        ok(web(user, "createPlaylist", "playlistId", playlist, "songId", second, "songId", first));
        ok(web(user, "savePlayQueue", "id", first, "id", second, "current", second, "position", "1000"));
    }

    private void expectEverything(final String user) {
        final JsonNode songs = web(user, "search3", "query", "", "songCount", "10").path("searchResult3").path("song");
        final JsonNode playlists = web(user, "getPlaylists").path("playlists").path("playlist");
        final JsonNode queue = web(user, "getPlayQueue").path("playQueue");

        assertThat(web(user, "getStarred2").path("starred2").path("song")).hasSize(1)
                .allSatisfy(song -> assertThat(song.path("id").asString()).isEqualTo(first));
        assertThat(songs).anySatisfy(song -> {
            assertThat(song.path("id").asString()).isEqualTo(second);
            assertThat(song.path("userRating").asInt()).isEqualTo(4);
        }).anySatisfy(song -> {
            assertThat(song.path("id").asString()).isEqualTo(first);
            assertThat(song.path("playCount").asInt()).isEqualTo(1);
        });
        assertThat(playlists).hasSize(1);
        assertThat(playlists.get(0).path("owner").asString()).isEqualTo(user);
        assertThat(web(user, "getPlaylist", "id", playlists.get(0).path("id").asString()).path("playlist").path("entry"))
                .extracting(entry -> entry.path("id").asString()).containsExactly(second, first);
        assertThat(queue.path("current").asString()).isEqualTo(second);
        assertThat(queue.path("entry")).hasSize(2);
        assertThat(queue.path("username").asString()).isEqualTo(user);
    }

    private void expectCopies() {
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM track_listening WHERE rating = 4").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM track_listening WHERE liked_at IS NOT NULL AND play_count = 1").query(Long.class).single()).isEqualTo(1);
    }

    /**
     * @param known whether the user was in Navidrome before Spexify kept a name of its own for them there, and so is
     *              known by the address they had then
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theUserKeepsEverythingAndTheirAppsGoOnWorking(final boolean known) {
        me(old);
        if (known) {
            jdbcClient.sql("UPDATE app_user SET navidrome_username = username WHERE username = ?").param(old).update();
        }

        final String password = appPassword(old);
        final String key = apiKey(old);
        final String navidromeUsername = navidromeUsername(old);

        listen(old);
        expectEverything(old);

        changeEmail(old, changed);
        // Before the user has been in the web, their apps know only the old address
        assertThat(app(old, password, "getPlaylists").path("playlists").path("playlist")).hasSize(1);

        assertThat(me(changed)).isEqualTo(changed);
        expectEverything(changed);
        assertThat(navidromeUsername(changed)).isEqualTo(navidromeUsername);
        assertThat(jobs.run(MaintenanceJob.LISTENING_SYNC)).isTrue();
        expectCopies();

        for (final String username : List.of(old, changed)) {
            final JsonNode playlists = app(username, password, "getPlaylists").path("playlists").path("playlist");

            assertThat(playlists).hasSize(1);
            // An app takes a playlist for the user's own when it is owned by the username it logged in with
            assertThat(playlists.get(0).path("owner").asString()).isEqualTo(username);
            assertThat(app(username, password, "getUser", "username", username).path("user").path("username").asString()).isEqualTo(username);
        }
        assertThat(call("getStarred2", Map.of("apiKey", key), null).path("starred2").path("song")).hasSize(1);
    }

    @Test
    void nothingIsLostWhenNavidromeIsDownWhileTheAddressChanges() {
        listen(old);
        changeEmail(old, changed);

        whileNavidromeIsDown(() -> {
            assertThat(me(changed)).isEqualTo(changed);
            jobs.run(MaintenanceJob.LISTENING_SYNC);
            expectCopies();
        });

        expectEverything(changed);
        jobs.run(MaintenanceJob.LISTENING_SYNC);
        expectCopies();
    }

    @Test
    void anAccountCreatedAgainWithTheSameAddressGetsInAndGetsNothingOfTheDeletedOnes() {
        final String password = appPassword(old);

        listen(old);
        deleteUser(old);
        createSpexifyUser(old);

        assertThat(me(old)).isEqualTo(old);
        assertThat(web(old, "getStarred2").path("starred2").path("song")).isEmpty();
        assertThat(web(old, "getPlaylists").path("playlists").path("playlist")).isEmpty();
        graphQl(old).document("{ appPasswords { id } }").execute().path("appPasswords").entityList(Object.class).hasSize(0);
        // The new account's own app password works, and the deleted one's is no way into anything
        ok(app(old, appPassword(old), "ping"));
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM app_user WHERE username IS NULL").query(Long.class).single()).isEqualTo(1);
        graphQl(ADMIN).document("{ users { username } }").execute()
                .path("users[?(@.username == '" + old + "')]").entityList(Object.class).hasSize(2);
        assertThat(app(old, password, "getPlaylists").path("playlists").path("playlist")).isEmpty();
    }

    @Test
    void whoeverGetsTheAddressNextGetsNothingWithItAndTheOneWhoHadItKeepsEverything() {
        final String other = "annan-" + old;
        final String password = appPassword(old);
        final String key = apiKey(old);

        createSpexifyUser(other);
        me(other);
        listen(old);
        changeEmail(old, changed);
        changeEmail(other, old);

        // The other account comes first, while Spexify still has the first one down with the address
        assertThat(me(old)).isEqualTo(old);
        assertThat(web(old, "getStarred2").path("starred2").path("song")).isEmpty();
        assertThat(web(old, "getPlaylists").path("playlists").path("playlist")).isEmpty();
        // The first one's apps are still theirs
        assertThat(app(old, password, "getPlaylists").path("playlists").path("playlist")).hasSize(1);
        assertThat(call("getPlaylists", Map.of("apiKey", key), null).path("playlists").path("playlist")).hasSize(1);
        assertThat(app(old, appPassword(old), "getPlaylists").path("playlists").path("playlist")).isEmpty();

        assertThat(me(changed)).isEqualTo(changed);
        expectEverything(changed);
        assertThat(me(old)).isEqualTo(old);
    }

    @Test
    void twoAccountsThatChangePlacesAndAskAtOnceKeepWhatIsTheirs() throws Exception {
        final String other = "annan-" + old;

        createSpexifyUser(other);
        me(other);
        listen(old);
        changeEmail(old, changed);
        changeEmail(other, old);
        changeEmail(changed, other);

        final List<String> users = List.of(old, other);

        users.forEach(AbstractIntegrationTest::token);
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<Boolean>> answers = new ArrayList<>();

            for (int i = 0; i < 16; i++) {
                final String user = users.get(i % 2);

                answers.add(executor.submit(() -> {
                    start.await();
                    ok(web(user, "getStarred2"));
                    return user.equals(me(user));
                }));
            }
            start.countDown();
            for (final Future<Boolean> answer : answers) {
                assertThat(answer.get()).isTrue();
            }
        }

        expectEverything(other);
        assertThat(web(old, "getStarred2").path("starred2").path("song")).isEmpty();
        assertThat(jdbcClient.sql("SELECT username FROM app_user WHERE username LIKE ?").param("%" + old).query(String.class).list())
                .containsExactlyInAnyOrder(old, other);
    }
}
