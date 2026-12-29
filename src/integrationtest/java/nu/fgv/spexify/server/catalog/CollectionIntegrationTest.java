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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Collections of albums: merging and splitting them, and the trash they go to.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class CollectionIntegrationTest extends AbstractIntegrationTest {

    private static final String TRASH = "mutation($id: ID!) { collectionTrash(id: $id) { trashedAt } }";
    private static final String RESTORE = "mutation($id: ID!) { collectionRestore(id: $id) { trashedAt } }";
    private static final String DELETE = "mutation($id: ID!) { collectionDelete(id: $id) }";
    private static final String TITLES = "{ collections { title } }";

    private String album(final String title) {
        final String id = graphQl(EDITOR).document("mutation($title: String) { albumCreate(input: {title: $title}) { id } }")
                .variable("title", title).execute()
                .path("albumCreate.id").entity(String.class).get();

        graphQl(EDITOR).document("mutation($id: ID!) { albumPublish(id: $id, published: true) { id } }").variable("id", id).execute().errors().verify();
        return id;
    }

    private String collection(final String title, final String... albumIds) {
        return graphQl(EDITOR).document("mutation($title: String!, $albums: [ID!]!) { collectionCreate(input: {title: $title, albumIds: $albums}) { id } }")
                .variables(Map.of("title", title, "albums", List.of(albumIds))).execute()
                .path("collectionCreate.id").entity(String.class).get();
    }

    private List<String> albumsOf(final String id) {
        return graphQl(EDITOR).document("query($id: ID!) { collection(id: $id) { albums { title } } }").variable("id", id).execute()
                .path("collection.albums[*].title").entityList(String.class).get();
    }

    @Test
    void mergedCollectionsGoToTheTrashAndAreRestoredWithTheirAlbums() {
        final String a = album("A");
        final String b = album("B");
        final String c = album("C");
        final String target = collection("Sjuttiotalet", a, b);
        final String source = collection("Åttiotalet", b, c);
        final String merge = "mutation($target: ID!, $sources: [ID!]!) { collectionsMerge(targetId: $target, sourceIds: $sources) { collection { id } added trashed } }";
        final Map<String, Object> variables = Map.of("target", target, "sources", List.of(source));

        expectError(graphQl(LISTENER).document(merge).variables(variables).execute(), "FORBIDDEN");
        graphQl(EDITOR).document(merge).variables(variables).execute()
                .path("collectionsMerge.collection.id").entity(String.class).isEqualTo(target)
                .path("collectionsMerge.added").entity(Integer.class).isEqualTo(1)
                .path("collectionsMerge.trashed").entity(Integer.class).isEqualTo(1);
        assertThat(albumsOf(target)).containsExactly("A", "B", "C");

        // Out of the lists, the pages and the albums' own lists, for editors too
        for (final String user : List.of(LISTENER, EDITOR)) {
            graphQl(user).document(TITLES).execute().path("collections[*].title").entityList(String.class).containsExactly("Sjuttiotalet");
            graphQl(user).document("query($id: ID!) { collection(id: $id) { id } }").variable("id", source).execute().path("collection").valueIsNull();
            graphQl(user).document("query($id: ID!) { album(id: $id) { collections { title } } }").variable("id", c).execute()
                    .path("album.collections[*].title").entityList(String.class).containsExactly("Sjuttiotalet");
        }
        expectError(graphQl(LISTENER).document("{ trash { collections { id } } }").execute(), "FORBIDDEN");
        graphQl(EDITOR).document("{ trash { collections { id trashedAt albums { title } } albums { id } } }").execute()
                .path("trash.collections[0].id").entity(String.class).isEqualTo(source)
                .path("trash.collections[0].trashedAt").hasValue()
                .path("trash.collections[0].albums[*].title").entityList(String.class).containsExactly("B", "C")
                .path("trash.albums").entityList(Object.class).hasSize(0);

        expectError(graphQl(LISTENER).document(RESTORE).variable("id", source).execute(), "FORBIDDEN");
        graphQl(EDITOR).document(RESTORE).variable("id", source).execute().path("collectionRestore.trashedAt").valueIsNull();
        assertThat(albumsOf(source)).containsExactly("B", "C");
        assertThat(albumsOf(target)).containsExactly("A", "B", "C");
    }

    @Test
    void aCollectionIsSplitInTheOrderItHas() {
        final String a = album("A");
        final String b = album("B");
        final String c = album("C");
        final String d = album("D");
        final String source = collection("Alla år", a, b, c, d);
        final String split = "mutation($id: ID!, $albums: [ID!]!) { collectionSplit(id: $id, albumIds: $albums, title: \"De första åren\") { id title } }";
        final Map<String, Object> variables = Map.of("id", source, "albums", List.of(c, a));

        expectError(graphQl(LISTENER).document(split).variables(variables).execute(), "FORBIDDEN");

        final String created = graphQl(EDITOR).document(split).variables(variables).execute()
                .path("collectionSplit.title").entity(String.class).isEqualTo("De första åren")
                .path("collectionSplit.id").entity(String.class).get();

        assertThat(albumsOf(created)).containsExactly("A", "C");
        assertThat(albumsOf(source)).containsExactly("B", "D");
    }

    @Test
    void theAlbumsOfACollectionAreSavedInANewOrder() {
        final String a = album("A");
        final String b = album("B");
        final String c = album("C");
        final String d = album("D");
        final String id = collection("Alla år", a, b, c);

        reorder(id, c, a, b);
        assertThat(albumsOf(id)).containsExactly("C", "A", "B");
        // Two that change places
        reorder(id, c, b, a);
        assertThat(albumsOf(id)).containsExactly("C", "B", "A");
        // A new one first
        reorder(id, d, c, b, a);
        assertThat(albumsOf(id)).containsExactly("D", "C", "B", "A");
        // One out of the middle, one moved
        reorder(id, a, d, b);
        assertThat(albumsOf(id)).containsExactly("A", "D", "B");
    }

    private void reorder(final String id, final String... albumIds) {
        graphQl(EDITOR).document("mutation($id: ID!, $albums: [ID!]!) { collectionUpdate(id: $id, input: {title: \"Alla år\", albumIds: $albums}) { id } }")
                .variables(Map.of("id", id, "albums", List.of(albumIds))).execute().errors().verify();
    }

    @Test
    void onlyAdminsDeleteCollectionsAndOnlyFromTheTrash() {
        final String a = album("A");
        final String first = collection("Första", a);
        final String second = collection("Andra", a);

        expectError(graphQl(LISTENER).document(TRASH).variable("id", first).execute(), "FORBIDDEN");
        expectError(graphQl(ADMIN).document(DELETE).variable("id", first).execute(), "BAD_REQUEST");
        for (final String id : List.of(first, second)) {
            graphQl(EDITOR).document(TRASH).variable("id", id).execute().path("collectionTrash.trashedAt").hasValue();
        }
        expectError(graphQl(EDITOR).document(DELETE).variable("id", first).execute(), "FORBIDDEN");
        graphQl(ADMIN).document(DELETE).variable("id", first).execute().errors().verify();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM album_collection").query(Long.class).single()).isEqualTo(1);

        expectError(graphQl(EDITOR).document("mutation { trashEmpty }").execute(), "FORBIDDEN");
        graphQl(ADMIN).document("mutation { trashEmpty }").execute().errors().verify();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM album_collection").query(Long.class).single()).isZero();
        // The albums stay
        graphQl(LISTENER).document("{ albums { id } }").execute().path("albums[0].id").entity(String.class).isEqualTo(a);
        assertThat(jdbcClient.sql("SELECT action FROM audit_entry WHERE entity_type = 'COLLECTION' ORDER BY id").query(String.class).list())
                .containsExactly("CREATE", "CREATE", "TRASH", "TRASH", "DELETE", "DELETE");
    }

    @Test
    void anAlbumDeletedForGoodLeavesTheCollectionsItWasInWorking() {
        final String a = album("A");
        final String b = album("B");
        final String c = album("C");
        final String kept = collection("Alla år", a, b, c);
        final String trashed = collection("Åttiotalet", a, b, c);

        graphQl(EDITOR).document(TRASH).variable("id", trashed).execute().errors().verify();
        graphQl(EDITOR).document("mutation($id: ID!) { albumTrash(id: $id) { id } }").variable("id", b).execute().errors().verify();
        graphQl(ADMIN).document("mutation($id: ID!) { albumDelete(id: $id) }").variable("id", b).execute().errors().verify();

        assertThat(albumsOf(kept)).containsExactly("A", "C");
        graphQl(EDITOR).document("{ trash { collections { albums { title } } } }").execute()
                .path("trash.collections[0].albums[*].title").entityList(String.class).containsExactly("A", "C");
        graphQl(EDITOR).document(RESTORE).variable("id", trashed).execute().errors().verify();
        graphQl(EDITOR).document("mutation($target: ID!, $sources: [ID!]!) { collectionsMerge(targetId: $target, sourceIds: $sources) { added } }")
                .variables(Map.of("target", kept, "sources", List.of(trashed))).execute()
                .path("collectionsMerge.added").entity(Integer.class).isEqualTo(0);
        assertThat(albumsOf(kept)).containsExactly("A", "C");
    }
}
