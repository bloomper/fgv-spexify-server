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
import nu.fgv.spexify.server.util.error.BadRequestException;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Album collections.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class CollectionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    @Mock
    private AlbumCollectionRepository repository;
    @Mock
    private AlbumRepository albumRepository;
    @Mock
    private CatalogService catalogService;
    @Mock
    private CallerService callerService;
    @Mock
    private AuditService auditService;
    private CollectionService service;

    private static Album album(final long id, final boolean listed) {
        final Album album = new Album();

        album.setId(id);
        album.setUuid(uuid(id));
        album.setTitle("Album " + id);
        album.setPublished(listed);
        return album;
    }

    @BeforeEach
    void setUp() {
        service = new CollectionService(repository, albumRepository, catalogService, callerService, auditService,
                Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(callerService.current()).thenReturn(TestCallers.listener());
    }

    @Test
    void listenersSeeOnlyListedAlbumsAndNotCollectionsWithoutThem() {
        final Album listed = album(1, true);
        final Album hidden = album(2, false);
        final AlbumCollection some = new AlbumCollection();
        final AlbumCollection none = new AlbumCollection();

        some.setTitle("Alla år");
        some.getAlbums().addAll(List.of(hidden, listed));
        none.setTitle("Tom");
        none.getAlbums().add(hidden);
        when(repository.findByTrashedAtIsNullOrderByTitleAsc()).thenReturn(List.of(some, none));
        when(catalogService.toDto(any(), any())).thenAnswer(invocation -> {
            final Album album = invocation.getArgument(0);

            return new CatalogDtos.AlbumDto(album.getUuid(), album.getTitle(), null, null, null, List.of(), false,
                    album.isPublished(), null, null, null, 0, 0, Instant.EPOCH, null, null, null, null, null, null, false, 0);
        });

        assertThat(service.collections()).singleElement().satisfies(collection -> {
            assertThat(collection.title()).isEqualTo("Alla år");
            assertThat(collection.albums()).extracting(CatalogDtos.AlbumDto::id).containsExactly(listed.getUuid());
        });
    }

    @Test
    void collectionsOfAnAlbumAreTheOnesItIsVisibleIn() {
        final Album listed = album(1, true);
        final AlbumCollection collection = new AlbumCollection();

        collection.setTitle("Alla år");
        collection.getAlbums().add(listed);
        when(repository.findContaining(List.of(listed.getUuid(), uuid(9)))).thenReturn(List.of(collection));

        assertThat(service.collectionsOf(List.of(listed.getUuid(), uuid(9)))).satisfies(refs -> {
            assertThat(refs.get(listed.getUuid())).extracting(CollectionService.CollectionRefDto::title).containsExactly("Alla år");
            assertThat(refs.get(uuid(9))).isEmpty();
        });
    }

    @Test
    void listenersCannotChangeCollectionsAndEditorsCannotDeleteThemForGood() {
        final var input = new CollectionService.CollectionInput("Alla år", null, List.of());

        assertThatThrownBy(() -> service.create(input)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.trash(uuid(1), true)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.trash(uuid(1), false)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.trashed()).isInstanceOf(AccessDeniedException.class);
        when(callerService.current()).thenReturn(TestCallers.editor());
        assertThatThrownBy(() -> service.delete(uuid(1))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.emptyTrash()).isInstanceOf(AccessDeniedException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void aCollectionNeedsATitleAndAlbumsOutsideTheTrash() {
        final Album trashed = album(1, true);

        trashed.setTrashedAt(Instant.now());
        when(callerService.current()).thenReturn(TestCallers.editor());
        when(albumRepository.findByUuidIn(any())).thenReturn(List.of(trashed));

        assertThatThrownBy(() -> service.create(new CollectionService.CollectionInput(" ", null, List.of())))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create(new CollectionService.CollectionInput("Alla år", null, List.of(trashed.getUuid()))))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void editorsKeepTheAlbumsInTheGivenOrder() {
        final Album first = album(1, true);
        final Album second = album(2, true);
        final AlbumCollection collection = new AlbumCollection();

        when(callerService.current()).thenReturn(TestCallers.editor());
        when(repository.findByUuid(uuid(50))).thenReturn(Optional.of(collection));
        when(albumRepository.findByUuidIn(any())).thenReturn(List.of(first, second));

        service.update(uuid(50), new CollectionService.CollectionInput(" Alla år ", " ", List.of(second.getUuid(), first.getUuid())));

        assertThat(collection.getTitle()).isEqualTo("Alla år");
        assertThat(collection.getDescription()).isNull();
        assertThat(collection.getAlbums()).containsExactly(second, first);
        verify(auditService).record(any(), any(), any(), any());
    }

    @Test
    void aCollectionInTheTrashIsShownNowhereElseUntilItIsRestoredWithItsAlbums() {
        final Album album = album(1, true);
        final AlbumCollection collection = new AlbumCollection();

        collection.setTitle("Alla år");
        collection.getAlbums().add(album);
        when(callerService.current()).thenReturn(TestCallers.editor());
        when(repository.findByUuid(uuid(50))).thenReturn(Optional.of(collection));

        assertThat(service.trash(uuid(50), true).trashedAt()).isEqualTo(NOW);
        assertThat(service.collection(uuid(50))).isNull();
        assertThatThrownBy(() -> service.update(uuid(50), new CollectionService.CollectionInput("Nytt namn", null, List.of())))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("error.collection.trashed");

        assertThat(service.trash(uuid(50), false).trashedAt()).isNull();
        assertThat(service.collection(uuid(50))).isNotNull();
        assertThat(collection.getAlbums()).containsExactly(album);
        verify(auditService).record(eq("TRASH"), eq("COLLECTION"), eq(collection.getUuid()), any());
        verify(auditService).record(eq("RESTORE"), eq("COLLECTION"), eq(collection.getUuid()), any());
    }

    @Test
    void adminsDeleteOnlyCollectionsInTheTrash() {
        final AlbumCollection collection = new AlbumCollection();

        collection.setTitle("Alla år");
        when(callerService.current()).thenReturn(TestCallers.admin());
        when(repository.findByUuid(uuid(50))).thenReturn(Optional.of(collection));

        assertThatThrownBy(() -> service.delete(uuid(50))).isInstanceOf(BadRequestException.class).hasMessageContaining("error.collection.notTrashed");
        verify(repository, never()).delete(any());

        collection.setTrashedAt(NOW);
        service.delete(uuid(50));
        verify(repository).delete(collection);
    }

    @Test
    void emptyingTheTrashDeletesTheCollectionsInIt() {
        final AlbumCollection collection = new AlbumCollection();

        collection.setTitle("Alla år");
        when(callerService.current()).thenReturn(TestCallers.admin());
        when(repository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()).thenReturn(List.of(collection));

        service.emptyTrash();

        verify(repository).delete(collection);
        verify(auditService).record(eq("DELETE"), eq("COLLECTION"), eq(collection.getUuid()), any());
    }
}
