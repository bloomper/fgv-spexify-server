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

import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexify.server.audit.AuditService;
import nu.fgv.spexify.server.media.LibraryPlacer;
import nu.fgv.spexify.server.media.MediaStorage;
import nu.fgv.spexify.server.navidrome.LibraryScanner;
import nu.fgv.spexify.server.user.Caller;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.StoredText;
import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Merging albums into one and splitting one into two, for the albums an import (or a person) got wrong: the wiki's
 * record next to the archive's recording of it, or one folder of takes and masters that is really two albums.
 *
 * <p>Tracks move with their audio files, which live in a folder per album; the move is undone with the transaction.
 * Nothing is deleted but the entries of the discography that a merge folds into the recording of the same number, and
 * the albums a merge empties are put in the trash, where they can be restored.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Service
public class AlbumRestructuring {

    /** How many albums one merge takes in. */
    static final int MAX_SOURCES = 20;

    /**
     * @param albumId the album the others were merged into
     * @param moved   how many tracks were moved into it
     * @param folded  how many entries without audio were folded into the recording of the same number
     * @param trashed how many albums were put in the trash
     */
    public record MergeResult(UUID albumId, int moved, int folded, int trashed) {
    }

    private final AlbumRepository albumRepository;
    private final TrackRepository trackRepository;
    private final AlbumKindService kindService;
    private final CallerService callerService;
    private final MediaStorage storage;
    private final LibraryPlacer placer;
    private final LibraryScanner scanner;
    private final AuditService auditService;
    private final Clock clock;

    public AlbumRestructuring(final AlbumRepository albumRepository, final TrackRepository trackRepository,
                              final AlbumKindService kindService, final CallerService callerService,
                              final MediaStorage storage, final LibraryPlacer placer, final LibraryScanner scanner,
                              final AuditService auditService, final Clock clock) {
        this.albumRepository = albumRepository;
        this.trackRepository = trackRepository;
        this.kindService = kindService;
        this.callerService = callerService;
        this.storage = storage;
        this.placer = placer;
        this.scanner = scanner;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * EDITOR. Moves the tracks of the other albums into the target, which keeps its own fields (those it lacks are filled
     * from the others) and is left with all the tracks. An entry without audio that has the number of a recording in the
     * other album (the wiki's record and the archive's audio) is folded into the recording, which keeps the place of the
     * entry and takes the melody, lyrics author, arranger and lyrics it lacks. The other albums go to the trash.
     */
    @Transactional
    public MergeResult merge(final UUID targetId, final List<UUID> sourceIds) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final List<UUID> others = sourceIds.stream().distinct().filter(id -> !id.equals(targetId)).toList();

        if (others.isEmpty()) {
            throw new BadRequestException("error.album.mergeNothing");
        }
        if (others.size() > MAX_SOURCES) {
            throw new BadRequestException("error.album.mergeTooMany", MAX_SOURCES);
        }

        final Album target = editableAlbum(targetId);
        final List<Album> sources = others.stream().map(this::editableAlbum).toList();
        final List<Track> appended = new ArrayList<>();
        int folded = 0;

        for (final Album source : sources) {
            for (final Track track : source.getTracks().stream().filter(t -> !t.isTrashed())
                    .sorted(Comparator.comparingInt(Track::getDiscNumber).thenComparingInt(Track::getTrackNumber)).toList()) {
                final Track counterpart = counterpart(target, track, appended);

                if (counterpart == null) {
                    move(track, source, target);
                    appended.add(track);
                } else {
                    fold(target, source, counterpart, track);
                    folded++;
                }
            }
            fill(target, source);
        }
        append(target, appended);
        for (final Album source : sources) {
            source.setTrashedAt(clock.instant());
            place(source);
        }
        place(target);
        auditService.record("UPDATE", "ALBUM", target.getUuid(), StoredText.of("audit.album.merge", target.getTitle(),
                String.valueOf(sources.size()), String.valueOf(appended.size()), String.valueOf(folded)));
        return new MergeResult(target.getUuid(), appended.size(), folded, sources.size());
    }

    /**
     * EDITOR. Moves the given tracks into a new album about the same spex, unpublished, of the kind given (the album's
     * own by default), numbered from 1 in their order. At least one track must stay in the album.
     *
     * @return the new album
     */
    @Transactional
    public UUID split(final UUID albumId, final List<UUID> trackIds, final String title, final @Nullable UUID kindId) {
        final Caller caller = callerService.current();

        caller.requireEditor();
        if (title == null || title.isBlank()) {
            throw new BadRequestException("error.album.splitTitle");
        }

        final Album source = editableAlbum(albumId);
        final Map<UUID, Track> own = source.getTracks().stream().filter(t -> !t.isTrashed())
                .collect(Collectors.toMap(Track::getUuid, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        final List<UUID> wanted = trackIds.stream().distinct().toList();

        if (wanted.isEmpty() || !own.keySet().containsAll(wanted)) {
            throw new BadRequestException("error.album.splitTracks");
        }
        if (wanted.size() == own.size()) {
            throw new BadRequestException("error.album.splitAll");
        }

        final Album created = new Album();

        created.setTitle(title.strip());
        created.setYear(source.getYear());
        created.setKind(kindId == null ? source.getKind() : kindService.kindOrDefault(kindId));
        source.getSpex().forEach(ref -> created.getSpex().add(copy(ref)));
        albumRepository.save(created);

        final List<Track> moving = own.values().stream().filter(t -> wanted.contains(t.getUuid())).toList();
        int number = 0;

        for (final Track track : moving) {
            move(track, source, created);
            track.setDiscNumber(1);
            track.setTrackNumber(++number);
        }
        place(source);
        place(created);
        auditService.record("CREATE", "ALBUM", created.getUuid(), StoredText.of("audit.album.split", source.getTitle(),
                created.getTitle(), String.valueOf(moving.size())));
        return created.getUuid();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /**
     * A track of the target with the number of this one, of which exactly one has audio, that no earlier merge step has
     * taken in: the entry of the discography and the recording of one number.
     */
    private static @Nullable Track counterpart(final Album target, final Track track, final List<Track> appended) {
        if (track.getNumberId() == null) {
            return null;
        }
        return target.getTracks().stream()
                .filter(t -> !t.isTrashed() && !appended.contains(t))
                .filter(t -> track.getNumberId().equals(t.getNumberId()) && t.hasAudio() != track.hasAudio())
                .findFirst().orElse(null);
    }

    /**
     * The recording takes the entry's place and fills what it lacks from the entry; the entry is deleted.
     */
    private void fold(final Album target, final Album source, final Track counterpart, final Track track) {
        final Track keep = counterpart.hasAudio() ? counterpart : track;
        final Track drop = keep == counterpart ? track : counterpart;

        fillFrom(keep, drop);
        if (keep == track) {
            keep.setDiscNumber(counterpart.getDiscNumber());
            keep.setSide(counterpart.getSide());
            keep.setTrackNumber(counterpart.getTrackNumber());
            move(keep, source, target);
            target.getTracks().remove(drop);
        } else {
            source.getTracks().remove(drop);
        }
        trackRepository.delete(drop);
    }

    private static void fillFrom(final Track keep, final Track from) {
        if (blank(keep.getMelody())) {
            keep.setMelody(from.getMelody());
        }
        if (blank(keep.getLyricsAuthor())) {
            keep.setLyricsAuthor(from.getLyricsAuthor());
        }
        if (blank(keep.getArranger())) {
            keep.setArranger(from.getArranger());
        }
        if (blank(keep.getPerformers())) {
            keep.setPerformers(from.getPerformers());
        }
        if (blank(keep.getLyrics()) && !blank(from.getLyrics())) {
            keep.setLyrics(from.getLyrics());
            keep.setLyricsSynced(from.isLyricsSynced());
        }
    }

    /**
     * The tracks that were moved in continue after the album's own, on its last disc; its own numbers are left as they
     * are (they may be the recording's real ones).
     */
    private static void append(final Album target, final List<Track> appended) {
        final List<Track> own = target.getTracks().stream().filter(t -> !t.isTrashed() && !appended.contains(t)).toList();
        final int disc = own.stream().mapToInt(Track::getDiscNumber).max().orElse(1);
        int next = own.stream().filter(t -> t.getDiscNumber() == disc).mapToInt(Track::getTrackNumber).max().orElse(0);

        for (final Track track : appended) {
            track.setDiscNumber(disc);
            track.setTrackNumber(++next);
        }
        target.getTracks().sort(Comparator.comparingInt(Track::getDiscNumber).thenComparingInt(Track::getTrackNumber));
    }

    /**
     * What the target lacks of the album's own fields, from the other album: its dates, catalogue number, medium,
     * conductor, description, covers and spex.
     */
    private void fill(final Album target, final Album source) {
        if (target.getYear() == null) {
            target.setYear(source.getYear());
        }
        if (blank(target.getCatalogueNumber())) {
            target.setCatalogueNumber(source.getCatalogueNumber());
        }
        if (target.getMedium() == null) {
            target.setMedium(source.getMedium());
        }
        if (blank(target.getReleased())) {
            target.setReleased(source.getReleased());
        }
        if (blank(target.getRecorded())) {
            target.setRecorded(source.getRecorded());
        }
        if (blank(target.getConductor())) {
            target.setConductor(source.getConductor());
        }
        if (blank(target.getDescription())) {
            target.setDescription(source.getDescription());
        }
        source.getSpex().stream().filter(ref -> target.getSpex().stream().noneMatch(own -> own.getId().equals(ref.getId())))
                .forEach(ref -> target.getSpex().add(copy(ref)));
        try {
            if (target.getCoverExtension() == null && source.getCoverExtension() != null && Files.isRegularFile(storage.coverFile(source))) {
                target.setCoverExtension(source.getCoverExtension());
                storage.replaceCover(target, null, Files.readAllBytes(storage.coverFile(source)));
            }
            if (target.getBackCoverExtension() == null && source.getBackCoverExtension() != null
                    && Files.isRegularFile(storage.backCoverFile(source))) {
                final String extension = source.getBackCoverExtension();

                target.setBackCoverExtension(extension);
                storage.replaceBackCover(target, null, Files.readAllBytes(storage.backCoverFile(source)));
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void move(final Track track, final Album from, final Album to) {
        try {
            storage.moveToAlbum(track, from, to);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        from.getTracks().remove(track);
        track.setAlbum(to);
        to.getTracks().add(track);
        // The tags name the album, and Navidrome knows the file by where it is
        track.setTagsHash(null);
        track.setNavidromeId(null);
    }

    private void place(final Album album) {
        if (placer.place(album)) {
            scanner.requestScan();
        }
    }

    private Album editableAlbum(final UUID id) {
        final Album album = albumRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));

        if (album.isTrashed()) {
            throw new BadRequestException("error.album.trashed");
        }
        return album;
    }

    private static SpexRef copy(final SpexRef ref) {
        final SpexRef copy = new SpexRef();

        copy.setId(ref.getId());
        copy.setParentId(ref.getParentId());
        copy.setTitle(ref.getTitle());
        copy.setYear(ref.getYear());
        copy.setRevival(ref.getRevival());
        copy.setCategoryId(ref.getCategoryId());
        copy.setCategoryName(ref.getCategoryName());
        copy.setRefreshedAt(ref.getRefreshedAt());
        return copy;
    }

    private static boolean blank(final @Nullable String text) {
        return text == null || text.isBlank();
    }
}
