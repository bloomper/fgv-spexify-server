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

import nu.fgv.spexify.server.TestCallers;
import nu.fgv.spexify.server.audit.AuditService;
import nu.fgv.spexify.server.user.CallerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static nu.fgv.spexify.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Merging collections and splitting one: which albums go where, and what is refused.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class CollectionRestructuringTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    @Mock
    private AlbumCollectionRepository repository;
    @Mock
    private CallerService callerService;
    @Mock
    private AuditService auditService;

    private CollectionRestructuring restructuring;

    @BeforeEach
    void setUp() {
        restructuring = new CollectionRestructuring(repository, callerService, auditService, Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(callerService.current()).thenReturn(TestCallers.editor());
    }

    private AlbumCollection collection(final long id, final String title, final Album... albums) {
        final AlbumCollection collection = new AlbumCollection();

        collection.setId(id);
        collection.setUuid(uuid(id));
        collection.setTitle(title);
        collection.getAlbums().addAll(List.of(albums));
        lenient().when(repository.findByUuid(collection.getUuid())).thenReturn(Optional.of(collection));
        return collection;
    }

    private static Album album(final long id) {
        final Album album = new Album();

        album.setId(id);
        album.setUuid(uuid(id));
        album.setTitle("Album " + id);
        return album;
    }

    @Test
    void mergeAppendsTheOtherAlbumsInOrderWithoutRepeatingOneAndTrashesTheOtherCollections() {
        final Album one = album(1);
        final Album two = album(2);
        final Album three = album(3);
        final Album four = album(4);
        final AlbumCollection target = collection(10, "Sjuttiotalet", one, two);
        final AlbumCollection eighties = collection(11, "Åttiotalet", two, three);
        final AlbumCollection nineties = collection(12, "Nittiotalet", four);

        eighties.setDescription("Åren 1980–1989");

        final CollectionRestructuring.MergeResult result = restructuring.merge(target.getUuid(),
                List.of(eighties.getUuid(), nineties.getUuid(), target.getUuid()));

        assertThat(result).isEqualTo(new CollectionRestructuring.MergeResult(target.getUuid(), 2, 2));
        assertThat(target.getAlbums()).containsExactly(one, two, three, four);
        assertThat(target.getDescription()).isEqualTo("Åren 1980–1989");
        assertThat(target.getTitle()).isEqualTo("Sjuttiotalet");
        // In the trash with the albums they had, so that they can be restored
        assertThat(List.of(eighties, nineties)).extracting(AlbumCollection::getTrashedAt).containsOnly(NOW);
        assertThat(eighties.getAlbums()).containsExactly(two, three);
        verify(repository, never()).delete(any());
    }

    @Test
    void mergeNeedsAnotherCollection() {
        final AlbumCollection target = collection(10, "Sjuttiotalet", album(1));

        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(target.getUuid())))
                .hasMessageContaining("error.collection.mergeNothing");
    }

    @Test
    void splitMovesTheChosenAlbumsToANewCollectionInTheirOrder() {
        final Album one = album(1);
        final Album two = album(2);
        final Album three = album(3);
        final AlbumCollection source = collection(10, "Alla år", one, two, three);

        final UUID created = restructuring.split(source.getUuid(), List.of(three.getUuid(), two.getUuid()), " De första åren ");

        assertThat(created).isNotNull();
        assertThat(source.getAlbums()).containsExactly(one);
        verify(repository).save(argThat((AlbumCollection saved) ->
                saved.getTitle().equals("De första åren") && saved.getAlbums().equals(List.of(two, three))));
    }

    @Test
    void splitRefusesEverythingNothingAnUnknownAlbumAndNoTitle() {
        final Album one = album(1);
        final Album two = album(2);
        final AlbumCollection source = collection(10, "A", one, two);

        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid(), two.getUuid()), "N"))
                .hasMessageContaining("error.collection.splitAll");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(), "N"))
                .hasMessageContaining("error.collection.splitAlbums");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(uuid(99)), "N"))
                .hasMessageContaining("error.collection.splitAlbums");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid()), " "))
                .hasMessageContaining("error.collection.invalid");
    }

    @Test
    void albumsInTheTrashNeitherMoveNorCountAsStaying() {
        final Album one = album(1);
        final Album trashed = album(2);
        final AlbumCollection source = collection(10, "A", one, trashed);

        trashed.setTrashedAt(NOW);
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid()), "N"))
                .hasMessageContaining("error.collection.splitAll");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(trashed.getUuid()), "N"))
                .hasMessageContaining("error.collection.splitAlbums");
    }

    @Test
    void aCollectionInTheTrashIsNeitherMergedNorSplit() {
        final AlbumCollection target = collection(10, "A", album(1), album(2));
        final AlbumCollection trashed = collection(11, "B", album(3), album(4));

        trashed.setTrashedAt(NOW);
        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(trashed.getUuid())))
                .hasMessageContaining("error.collection.trashed");
        assertThatThrownBy(() -> restructuring.merge(trashed.getUuid(), List.of(target.getUuid())))
                .hasMessageContaining("error.collection.trashed");
        assertThatThrownBy(() -> restructuring.split(trashed.getUuid(), List.of(uuid(3)), "N"))
                .hasMessageContaining("error.collection.trashed");
        assertThat(target.isTrashed()).isFalse();
    }

    @Test
    void listenersNeitherMergeNorSplit() {
        when(callerService.current()).thenReturn(TestCallers.listener());

        assertThatThrownBy(() -> restructuring.merge(uuid(10), List.of(uuid(11)))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> restructuring.split(uuid(10), List.of(uuid(1)), "N")).isInstanceOf(AccessDeniedException.class);
    }
}
