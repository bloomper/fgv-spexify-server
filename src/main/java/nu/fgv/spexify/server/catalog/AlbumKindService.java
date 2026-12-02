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
import nu.fgv.spexify.server.util.StoredText;
import nu.fgv.spexify.server.user.Caller;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.error.ConflictException;
import nu.fgv.spexify.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The album kinds: everyone reads them, admins add, rename, reorder and delete them. A kind that albums use, trashed
 * ones included, cannot be deleted, and neither can the last one.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class AlbumKindService {

    static final int MAX_NAME = 100;

    private final AlbumKindRepository repository;
    private final CallerService callerService;
    private final AuditService auditService;

    public AlbumKindService(final AlbumKindRepository repository, final CallerService callerService,
                            final AuditService auditService) {
        this.repository = repository;
        this.callerService = callerService;
        this.auditService = auditService;
    }

    static AlbumKindDto toDto(final AlbumKind kind) {
        return new AlbumKindDto(kind.getUuid(), kind.getNameSv(), kind.getNameEn(), kind.aliasList(), kind.getPosition());
    }

    private static String name(final @Nullable String value) {
        if (!StringUtils.hasText(value) || value.strip().length() > MAX_NAME) {
            throw new BadRequestException("error.albumKind.invalid");
        }
        return value.strip();
    }

    @Transactional(readOnly = true)
    public List<AlbumKindDto> kinds() {
        callerService.current().requireUserOrImport();
        return repository.findAllByOrderByPositionAscIdAsc().stream().map(AlbumKindService::toDto).toList();
    }

    /**
     * Whether each kind is the default, the first by position.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Boolean> defaults(final Collection<UUID> ids) {
        final UUID first = repository.findFirstByOrderByPositionAscIdAsc().map(AlbumKind::getUuid).orElse(null);

        return ids.stream().distinct().collect(Collectors.toMap(Function.identity(), id -> id.equals(first)));
    }

    /**
     * How many albums, trashed ones included, have each kind.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Integer> albumCounts(final Collection<UUID> ids) {
        final Map<Long, UUID> uuids = repository.findAll().stream().collect(Collectors.toMap(AlbumKind::getId, AlbumKind::getUuid));
        final Map<UUID, Integer> counts = new HashMap<>();

        for (final Object[] row : repository.countAlbumsByKind()) {
            counts.put(uuids.get((Long) row[0]), ((Number) row[1]).intValue());
        }
        return ids.stream().distinct().collect(Collectors.toMap(Function.identity(), id -> counts.getOrDefault(id, 0)));
    }

    /**
     * The kind for an album: the given one, or the default when none is given.
     */
    @Transactional(readOnly = true)
    public AlbumKind kindOrDefault(final @Nullable UUID id) {
        if (id == null) {
            return repository.findFirstByOrderByPositionAscIdAsc().orElseThrow(() -> new ResourceNotFoundException("error.albumKind.notFound", ""));
        }
        return kind(id);
    }

    @Transactional
    public AlbumKindDto create(final AlbumKindInput input) {
        callerService.current().requireAdmin();

        final AlbumKind kind = new AlbumKind();

        kind.setNameSv(name(input.nameSv()));
        kind.setNameEn(name(input.nameEn()));
        kind.setAliases(aliases(input.aliases()));
        kind.setPosition(repository.findAllByOrderByPositionAscIdAsc().stream().mapToInt(AlbumKind::getPosition).max().orElse(0) + 1);
        repository.save(kind);
        auditService.record("CREATE", "ALBUM_KIND", kind.getUuid(),
                StoredText.of("audit.albumKind.create", StoredText.of("audit.name", kind.getNameSv(), kind.getNameEn())));
        return toDto(kind);
    }

    @Transactional
    public AlbumKindDto update(final UUID id, final AlbumKindInput input) {
        callerService.current().requireAdmin();

        final AlbumKind kind = kind(id);

        kind.setNameSv(name(input.nameSv()));
        kind.setNameEn(name(input.nameEn()));
        if (input.aliases() != null) {
            kind.setAliases(aliases(input.aliases()));
        }
        auditService.record("UPDATE", "ALBUM_KIND", kind.getUuid(),
                StoredText.of("audit.albumKind.update", StoredText.of("audit.name", kind.getNameSv(), kind.getNameEn())));
        return toDto(kind);
    }

    @Transactional
    public List<AlbumKindDto> reorder(final List<UUID> ids) {
        final Caller caller = callerService.current();

        caller.requireAdmin();

        final List<AlbumKind> kinds = repository.findAll();
        final Map<UUID, AlbumKind> byId = kinds.stream().collect(Collectors.toMap(AlbumKind::getUuid, Function.identity()));

        if (ids.size() != kinds.size() || !byId.keySet().equals(new HashSet<>(ids))) {
            throw new BadRequestException("error.albumKind.reorder");
        }
        for (int i = 0; i < ids.size(); i++) {
            byId.get(ids.get(i)).setPosition(i + 1);
        }
        auditService.record("UPDATE", "ALBUM_KIND", null, StoredText.of("audit.albumKind.reorder"));
        return ids.stream().map(byId::get).map(AlbumKindService::toDto).toList();
    }

    @Transactional
    public void delete(final UUID id) {
        callerService.current().requireAdmin();

        final AlbumKind kind = kind(id);
        final long albums = repository.countAlbums(kind);

        if (albums > 0) {
            throw new ConflictException("error.albumKind.inUse", albums);
        }
        if (repository.count() <= 1) {
            throw new BadRequestException("error.albumKind.last");
        }
        repository.delete(kind);
        auditService.record("DELETE", "ALBUM_KIND", kind.getUuid(),
                StoredText.of("audit.albumKind.delete", StoredText.of("audit.name", kind.getNameSv(), kind.getNameEn())));
    }

    private AlbumKind kind(final UUID id) {
        return repository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.albumKind.notFound", id));
    }

    private static String aliases(final @Nullable List<String> aliases) {
        final String joined = aliases == null ? "" : aliases.stream().filter(org.springframework.util.StringUtils::hasText)
                .map(String::strip).distinct().collect(java.util.stream.Collectors.joining("\n"));

        if (joined.length() > 2000) {
            throw new BadRequestException("error.albumKind.name");
        }
        return joined;
    }

    /**
     * The kind whose Swedish or English name or one of whose aliases is the text, ignoring case and punctuation; for the
     * import (Spexipedia's docs/content-import.md, section 3).
     */
    @Transactional(readOnly = true)
    public java.util.Optional<AlbumKind> match(final @Nullable String text) {
        final String wanted = normalize(text);

        if (wanted.isEmpty()) {
            return java.util.Optional.empty();
        }
        return repository.findAllByOrderByPositionAscIdAsc().stream().filter(kind -> normalize(kind.getNameSv()).equals(wanted)
                        || normalize(kind.getNameEn()).equals(wanted) || kind.aliasList().stream().anyMatch(alias -> normalize(alias).equals(wanted)))
                .findFirst();
    }

    static String normalize(final @Nullable String text) {
        return text == null ? "" : text.strip().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /**
     * IMPORT. A new kind with the name in both languages.
     */
    @Transactional
    public AlbumKind createForImport(final String name) {
        callerService.current().requireImport();

        final AlbumKind kind = new AlbumKind();

        kind.setNameSv(name(name));
        kind.setNameEn(kind.getNameSv());
        kind.setPosition(repository.findAllByOrderByPositionAscIdAsc().stream().mapToInt(AlbumKind::getPosition).max().orElse(0) + 1);
        repository.save(kind);
        auditService.record("CREATE", "ALBUM_KIND", kind.getUuid(),
                StoredText.of("audit.albumKind.createForImport", StoredText.of("audit.name", kind.getNameSv(), kind.getNameEn())));
        return kind;
    }

    public record AlbumKindDto(UUID id, String nameSv, String nameEn, List<String> aliases, int position) {
    }

    public record AlbumKindInput(@Nullable String nameSv, @Nullable String nameEn, @Nullable List<String> aliases) {

        public AlbumKindInput(final @Nullable String nameSv, final @Nullable String nameEn) {
            this(nameSv, nameEn, null);
        }
    }
}
