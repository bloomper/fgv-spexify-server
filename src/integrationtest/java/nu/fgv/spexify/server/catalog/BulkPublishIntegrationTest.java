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

package nu.fgv.spexify.server.catalog;

import nu.fgv.spexify.server.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Publishing many albums and tracks at once, after a migration: each as publishing it on its own does.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class BulkPublishIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    private Path folder;

    @Test
    void editorsPublishTheAlbumsGivenOrEveryUnpublishedOne() throws Exception {
        final String first = createAlbum();
        final String track = createTrack(first);
        final String second = createAlbum();
        final String trashed = createAlbum();

        graphQl(EDITOR).document("mutation($id: ID!) { albumTrash(id: $id) { id } }").variable("id", trashed).execute().errors().verify();

        expectError(graphQl(LISTENER).document("mutation { albumsPublish }").execute(), "FORBIDDEN");
        graphQl(EDITOR).document("mutation($ids: [ID!]) { albumsPublish(ids: $ids) }").variable("ids", List.of(first))
                .execute().path("albumsPublish").entity(Integer.class).isEqualTo(1);
        graphQl(EDITOR).document("mutation { albumsPublish }").execute().path("albumsPublish").entity(Integer.class).isEqualTo(1);
        graphQl(EDITOR).document("mutation { albumsPublish }").execute().path("albumsPublish").entity(Integer.class).isEqualTo(0);

        graphQl(LISTENER).document("{ albums { id } }").execute()
                .path("albums[*].id").entityList(String.class).hasSize(2).contains(first, second);
        // As albumPublish publishes it: the track's file in Navidrome's folder, and in the audit log
        assertThat(inMusic(track)).isTrue();
        assertThat(audited("PUBLISH", "ALBUM")).isEqualTo(2);
    }

    @Test
    void editorsPublishTheTracksThatWaitInPublishedAlbums() throws Exception {
        final String album = createAlbum();

        graphQl(EDITOR).document("mutation($id: ID!) { albumPublish(id: $id, published: true) { id } }").variable("id", album).execute()
                .errors().verify();

        // Added to a published album, they wait for their own publishing; one is of the discography, without audio
        final String withAudio = createTrack(album);
        final String withoutAudio = graphQl(EDITOR)
                .document("mutation($album: ID!) { trackAdd(albumId: $album, input: {discNumber: 1, trackNumber: 2, title: \"Finalen\", lyricsSynced: false}) { id } }")
                .variable("album", album).execute().path("trackAdd.id").entity(String.class).get();
        final String unpublishedAlbum = createAlbum();
        final String ofUnpublishedAlbum = createTrack(unpublishedAlbum);
        graphQl(EDITOR).document("{ unpublishedTracks { id } }").execute()
                .path("unpublishedTracks[*].id").entityList(String.class).containsExactly(withAudio, withoutAudio);
        expectError(graphQl(LISTENER).document("{ unpublishedTracks { id } }").execute(), "FORBIDDEN");
        expectError(graphQl(LISTENER).document("mutation { tracksPublish }").execute(), "FORBIDDEN");

        graphQl(EDITOR).document("mutation { tracksPublish }").execute().path("tracksPublish").entity(Integer.class).isEqualTo(2);
        graphQl(EDITOR).document("mutation { tracksPublish }").execute().path("tracksPublish").entity(Integer.class).isEqualTo(0);

        graphQl(LISTENER).document("query($id: ID!) { album(id: $id) { tracks { id } } }").variable("id", album).execute()
                .path("album.tracks[*].id").entityList(String.class).containsExactly(withAudio);
        graphQl(EDITOR).document("{ unpublishedTracks { id } }").execute().path("unpublishedTracks").entityList(Object.class).hasSize(0);
        assertThat(inMusic(withAudio)).isTrue();
        assertThat(audited("PUBLISH", "TRACK")).isEqualTo(2);

        // The music server's page tells why the others cannot be played
        final String status = "{ libraryStatus { trackCount listedTrackCount withoutAudioTrackCount unpublishedTrackCount trashedTrackCount } }";

        graphQl(EDITOR).document(status).execute()
                .path("libraryStatus.trackCount").entity(Integer.class).isEqualTo(3)
                .path("libraryStatus.listedTrackCount").entity(Integer.class).isEqualTo(1)
                .path("libraryStatus.withoutAudioTrackCount").entity(Integer.class).isEqualTo(1)
                .path("libraryStatus.unpublishedTrackCount").entity(Integer.class).isEqualTo(1)
                .path("libraryStatus.trashedTrackCount").entity(Integer.class).isEqualTo(0);
        graphQl(EDITOR).document("mutation($id: ID!) { trackTrash(id: $id) { id } }").variable("id", ofUnpublishedAlbum).execute().errors().verify();
        graphQl(EDITOR).document(status).execute()
                .path("libraryStatus.unpublishedTrackCount").entity(Integer.class).isEqualTo(0)
                .path("libraryStatus.trashedTrackCount").entity(Integer.class).isEqualTo(1);
    }

    private boolean inMusic(final String trackId) throws Exception {
        try (var files = Files.walk(MEDIA.resolve("music"))) {
            return files.anyMatch(file -> file.getFileName().toString().startsWith(trackId + "."));
        }
    }

    private int audited(final String action, final String entityType) {
        return jdbcClient.sql("SELECT COUNT(*) FROM audit_entry WHERE action = ? AND entity_type = ?")
                .params(action, entityType).query(Integer.class).single();
    }

    private String createAlbum() {
        return graphQl(EDITOR)
                .document("mutation { albumCreate(input: {spexIds: [\"" + SPEX_ID + "\"]}) { id } }")
                .execute()
                .path("albumCreate.id").entity(String.class).get();
    }

    private String createTrack(final String albumId) throws Exception {
        return graphQl(EDITOR)
                .document("mutation($album: ID!, $upload: String!) { trackCreate(albumId: $album, uploadId: $upload) { id } }")
                .variables(Map.of("album", albumId, "upload", upload(EDITOR, flac(folder, 2))))
                .execute()
                .path("trackCreate.id").entity(String.class).get();
    }
}
