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

import nu.fgv.spexify.server.audit.AuditService;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.StoredText;
import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Merging collections into one and splitting one into two, as Spexflix does with its collections of videos. The albums
 * themselves are never changed or deleted; a collection is only a list of them. The collections a merge takes in are
 * put in the trash with the albums they had, where they can be restored.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class CollectionRestructuring {

    /** How many collections one merge takes in. */
    static final int MAX_SOURCES = 20;
    /** As long as a collection's title may be. */
    private static final int MAX_TITLE = 255;

    /**
     * @param collectionId the collection the others were merged into
     * @param added        how many albums it gained (an album it already held is not added twice)
     * @param trashed      how many collections were put in the trash
     */
    public record MergeResult(UUID collectionId, int added, int trashed) {
    }

    private final AlbumCollectionRepository repository;
    private final CallerService callerService;
    private final AuditService auditService;
    private final Clock clock;

    public CollectionRestructuring(final AlbumCollectionRepository repository, final CallerService callerService,
                                   final AuditService auditService, final Clock clock) {
        this.repository = repository;
        this.callerService = callerService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * EDITOR. Appends the albums of the other collections to the target's, in their order and without repeating an
     * album it already holds, and puts the other collections in the trash. The target keeps its title, and its
     * description unless it has none.
     */
    @Transactional
    public MergeResult merge(final UUID targetId, final List<UUID> sourceIds) {
        callerService.current().requireEditor();

        final List<UUID> others = sourceIds.stream().distinct().filter(id -> !id.equals(targetId)).toList();

        if (others.isEmpty()) {
            throw new BadRequestException("error.collection.mergeNothing");
        }
        if (others.size() > MAX_SOURCES) {
            throw new BadRequestException("error.collection.mergeTooMany", MAX_SOURCES);
        }

        final AlbumCollection target = editable(targetId);
        final List<AlbumCollection> sources = others.stream().map(this::editable).toList();
        final Instant now = clock.instant();
        int added = 0;

        for (final AlbumCollection source : sources) {
            for (final Album album : albums(source)) {
                if (!target.getAlbums().contains(album)) {
                    target.getAlbums().add(album);
                    added++;
                }
            }
            if (blank(target.getDescription())) {
                target.setDescription(source.getDescription());
            }
            source.setTrashedAt(now);
        }
        auditService.record("UPDATE", "COLLECTION", target.getUuid(), StoredText.of("audit.collection.merge", target.getTitle(),
                sources.stream().map(source -> source.getTitle() + " (" + albums(source).size() + ")").collect(Collectors.joining(", ")),
                String.valueOf(added)));
        return new MergeResult(target.getUuid(), added, sources.size());
    }

    /**
     * EDITOR. Moves the albums given into a new collection, in the order they have in this one. At least one album
     * must stay. Returns the new collection.
     */
    @Transactional
    public UUID split(final UUID id, final List<UUID> albumIds, final String title) {
        callerService.current().requireEditor();
        if (blank(title)) {
            throw new BadRequestException("error.collection.invalid");
        }

        final AlbumCollection source = editable(id);
        final List<UUID> wanted = albumIds.stream().distinct().toList();
        // Albums in the trash are not shown in the collection, so they neither move nor count as staying
        final List<UUID> held = albums(source).stream().filter(album -> !album.isTrashed()).map(Album::getUuid).toList();

        if (wanted.isEmpty() || !held.containsAll(wanted)) {
            throw new BadRequestException("error.collection.splitAlbums");
        }
        if (wanted.size() == held.size()) {
            throw new BadRequestException("error.collection.splitAll");
        }

        final AlbumCollection created = new AlbumCollection();
        final List<Album> moving = albums(source).stream().filter(album -> wanted.contains(album.getUuid())).toList();
        final String stripped = title.strip();

        created.setTitle(stripped.length() > MAX_TITLE ? stripped.substring(0, MAX_TITLE) : stripped);
        created.getAlbums().addAll(moving);
        source.getAlbums().removeAll(moving);
        repository.save(created);
        auditService.record("CREATE", "COLLECTION", created.getUuid(), StoredText.of("audit.collection.split", source.getTitle(),
                created.getTitle(), String.valueOf(moving.size())));
        return created.getUuid();
    }

    /**
     * The collection's albums; one that was deleted for good leaves its place in the list empty.
     */
    private static List<Album> albums(final AlbumCollection collection) {
        return collection.getAlbums().stream().filter(Objects::nonNull).toList();
    }

    private AlbumCollection editable(final UUID id) {
        final AlbumCollection collection = repository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.collection.notFound", id));

        if (collection.isTrashed()) {
            throw new BadRequestException("error.collection.trashed");
        }
        return collection;
    }

    private static boolean blank(final @Nullable String text) {
        return text == null || text.isBlank();
    }
}
