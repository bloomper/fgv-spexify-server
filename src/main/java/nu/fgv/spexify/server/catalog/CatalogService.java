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

import java.nio.file.StandardCopyOption;
import java.nio.file.Files;

import nu.fgv.spexify.server.util.StoredText;
import nu.fgv.spexify.server.util.Uuids;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexify.server.audit.AuditService;
import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumFilter;
import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumInput;
import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumSpexDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.CategoryDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.NumberTrackDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.ReplayGainDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.SearchResultDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackInput;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackRefDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrashDto;
import nu.fgv.spexify.server.media.AudioPreparer;
import nu.fgv.spexify.server.media.Covers;
import nu.fgv.spexify.server.media.LibraryPlacer;
import nu.fgv.spexify.server.media.Loudness;
import nu.fgv.spexify.server.media.MediaStorage;
import nu.fgv.spexify.server.media.PreparedAudio;
import nu.fgv.spexify.server.navidrome.LibraryScanner;
import nu.fgv.spexify.server.spex.SpexService;
import nu.fgv.spexify.server.upload.UploadService;
import nu.fgv.spexify.server.user.Caller;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The catalogue: reading albums and tracks as the caller may see them, and editing them. Every change is placed in the
 * media folder at once ({@link LibraryPlacer}) and recorded in the audit log.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Service
public class CatalogService {

    private static final int MAX_SEARCH = 50;
    private static final int MAX_TITLE = 255;
    private static final int MAX_SPEX = 20;

    private final AlbumRepository albumRepository;
    private final AlbumKindService kindService;
    private final TrackRepository trackRepository;
    private final CallerService callerService;
    private final SpexService spexService;
    private final LibraryPlacer placer;
    private final MediaStorage storage;
    private final AudioPreparer audioPreparer;
    private final nu.fgv.spexify.server.media.AudioProbe audioProbe;
    private final UploadService uploadService;
    private final LibraryScanner scanner;
    private final AuditService auditService;
    private final Clock clock;

    /**
     * Keeps every saved version of the lyrics; set by Spring, absent in some unit tests.
     */
    private nu.fgv.spexify.server.lyrics.@Nullable LyricsHistory lyricsHistory;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLyricsHistory(final nu.fgv.spexify.server.lyrics.LyricsHistory lyricsHistory) {
        this.lyricsHistory = lyricsHistory;
    }

    /**
     * The credits of Spexipedia's numbers, which tracks that are recordings of them show; set by Spring, absent in some
     * unit tests.
     */
    private nu.fgv.spexify.server.spex.@Nullable NumberCredits numberCredits;

    /**
     * The album media; set by Spring, absent in some unit tests (albums then keep their medium).
     */
    private @Nullable AlbumMediumService mediumService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNumberCredits(final nu.fgv.spexify.server.spex.NumberCredits numberCredits) {
        this.numberCredits = numberCredits;
    }

    /**
     * Spexregister's spexare, whom tracks credit by id; set by Spring, absent in some unit tests (credited spexare are
     * then unnamed).
     */
    private nu.fgv.spexify.server.spexare.@Nullable SpexareDirectory spexareDirectory;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSpexareDirectory(final nu.fgv.spexify.server.spexare.SpexareDirectory spexareDirectory) {
        this.spexareDirectory = spexareDirectory;
    }

    /**
     * EDITOR. Published spexare in Spexregister matching a name, for crediting them on tracks.
     */
    public List<nu.fgv.spexify.server.spexare.SpexareDirectory.SpexareDto> spexareSearch(final String q) {
        callerService.current().requireEditor();
        return spexareDirectory == null ? List.of() : spexareDirectory.search(q.length() > 100 ? q.substring(0, 100) : q);
    }

    /**
     * USER. A published spexare by the name Spexregister has for them; null when it does not name them.
     */
    public nu.fgv.spexify.server.spexare.SpexareDirectory.@Nullable SpexareDto creditSpexare(final UUID id) {
        callerService.current().requireUser();

        final String name = spexareDirectory == null ? null : spexareDirectory.names(List.of(id)).get(id);

        return name == null ? null : new nu.fgv.spexify.server.spexare.SpexareDirectory.SpexareDto(id, name);
    }

    /**
     * Who a track credits as performers, lyrics authors and arrangers ({@link TrackPeople}).
     */
    List<CatalogDtos.PersonDto> people(final Track track) {
        return TrackPeople.of(track, numberCredits, spexareDirectory);
    }

    static final int MAX_PEOPLE = 100;
    /** How many numbers Spexarkivet may ask for at a time; further ones are left out. */
    private static final int MAX_NUMBERS = 500;

    /**
     * The people to credit with a kind: a spexare by id, otherwise a name, as written; rows with neither are left out.
     */
    static List<TrackPerson> toPeople(final CreditKind kind, final List<CatalogDtos.PersonInput> inputs) {
        final List<TrackPerson> people = inputs.stream()
                .filter(input -> input.spexareId() != null || StringUtils.hasText(input.name()))
                .map(input -> input.spexareId() != null
                        ? TrackPerson.spexare(kind, input.spexareId())
                        : TrackPerson.named(kind, limit(input.name().strip().replaceAll("\\s+", " "))))
                .toList();

        if (people.size() > MAX_PEOPLE) {
            throw new BadRequestException("error.track.invalid");
        }
        return people;
    }

    /**
     * Names written together, as a file's tags or an import have them ("Kören, Solisten & Orkestern"), as people
     * outside FGV.
     */
    static List<TrackPerson> namedPeople(final CreditKind kind, final @Nullable String names) {
        return BrowseService.split(names).stream().map(name -> TrackPerson.named(kind, limit(name))).toList();
    }

    /**
     * Names written together ({@link #namedPeople}) as people to credit.
     */
    public static List<CatalogDtos.PersonInput> named(final @Nullable String names) {
        return BrowseService.split(names).stream().map(CatalogDtos.PersonInput::named).toList();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMediumService(final AlbumMediumService mediumService) {
        this.mediumService = mediumService;
    }

    public CatalogService(final AlbumRepository albumRepository, final AlbumKindService kindService,
                          final TrackRepository trackRepository,
                          final CallerService callerService, final SpexService spexService, final LibraryPlacer placer,
                          final MediaStorage storage, final AudioPreparer audioPreparer,
                          final nu.fgv.spexify.server.media.AudioProbe audioProbe, final UploadService uploadService,
                          final LibraryScanner scanner, final AuditService auditService, final Clock clock) {
        this.albumRepository = albumRepository;
        this.kindService = kindService;
        this.trackRepository = trackRepository;
        this.callerService = callerService;
        this.spexService = spexService;
        this.placer = placer;
        this.storage = storage;
        this.audioPreparer = audioPreparer;
        this.audioProbe = audioProbe;
        this.uploadService = uploadService;
        this.scanner = scanner;
        this.auditService = auditService;
        this.clock = clock;
    }

    // ---------------------------------------------------------------------------------------------------- reading

    private static void setAudio(final Track track, final PreparedAudio audio) {
        track.setFileExtension(audio.format().extension());
        track.setFileFormat(audio.format().name());
        track.setFileSize(audio.size());
        track.setFileChecksum(audio.checksum());
        track.setDurationMs(audio.probe().durationMs());
        track.setBitrate(audio.probe().bitrateKbps());
        track.setLoudness(audio.loudness());
    }

    static int parseNumber(final @Nullable String value, final int fallback) {
        if (value == null) {
            return fallback;
        }

        final String number = value.contains("/") ? value.substring(0, value.indexOf('/')) : value;

        try {
            final int parsed = Integer.parseInt(number.strip());

            return parsed > 0 ? parsed : fallback;
        } catch (final NumberFormatException e) {
            return fallback;
        }
    }

    static String titleFromFileName(final String fileName) {
        final String base = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
        final String withoutNumber = base.replaceFirst("^\\d{1,3}\\s*[-._ ]\\s*", "").replace('_', ' ').strip();

        return withoutNumber.isEmpty() ? base : withoutNumber;
    }

    private static @Nullable String blankToNull(final @Nullable String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    private static String limit(final String value) {
        return value.length() > MAX_TITLE ? value.substring(0, MAX_TITLE) : value;
    }

    private static TrackRefDto toRef(final Track track) {
        return new TrackRefDto(track.getUuid(), track.getTitle(), track.getDiscNumber(), track.getTrackNumber(),
                track.getAlbum().getUuid(), track.getAlbum().getTitle(),
                track.getAlbum().mainSpex() == null ? null : track.getAlbum().mainSpex().getId());
    }

    private static @Nullable UUID categoryId(final Album album) {
        return album.mainSpex() == null ? null : album.mainSpex().getCategoryId();
    }

    /**
     * Whether the text is part of the album's title, its catalogue number or one of its spex's titles, in any case; a
     * blank text matches every album.
     */
    static boolean matches(final Album album, final @Nullable String text) {
        if (text == null || text.isBlank()) {
            return true;
        }

        final String q = text.strip().toLowerCase(Locale.ROOT);

        return contains(album.getTitle(), q) || contains(album.getCatalogueNumber(), q)
                || album.getSpex().stream().anyMatch(spex -> contains(spex.getTitle(), q));
    }

    private static boolean contains(final @Nullable String value, final String q) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(q);
    }

    @Transactional(readOnly = true)
    public List<AlbumDto> albums(final @Nullable AlbumFilter filter) {
        final Caller caller = callerService.current();

        caller.requireUser();

        final boolean unpublished = filter != null && Boolean.TRUE.equals(filter.includeUnpublished()) && caller.isEditor();
        final List<Album> albums = unpublished
                ? albumRepository.findByTrashedAtIsNullOrderByYearDescTitleAsc()
                : albumRepository.findByPublishedTrueAndTrashedAtIsNullOrderByYearDescTitleAsc();

        return albums.stream()
                .filter(album -> filter == null || filter.categoryId() == null || filter.categoryId().equals(categoryId(album)))
                .filter(album -> filter == null || filter.year() == null || filter.year().equals(album.getYear()))
                .filter(album -> filter == null || filter.spexId() == null || album.isAbout(filter.spexId()))
                .filter(album -> filter == null || filter.kindId() == null || filter.kindId().equals(album.getKind().getUuid()))
                .filter(album -> filter == null || filter.fromYear() == null || (album.getYear() != null && album.getYear() >= filter.fromYear()))
                .filter(album -> filter == null || filter.toYear() == null || (album.getYear() != null && album.getYear() <= filter.toYear()))
                .filter(album -> filter == null || matches(album, filter.q()))
                .map(album -> toDto(album, caller))
                .toList();
    }

    /**
     * The listed tracks of the listed albums the filter lists, newest album first, in album order. Unpublished albums
     * are never included.
     */
    @Transactional(readOnly = true)
    public List<TrackDto> listedTracks(final @Nullable AlbumFilter filter) {
        final Set<UUID> albums = albums(filter == null ? null : new AlbumFilter(filter.categoryId(), filter.year(), filter.spexId(),
                false, filter.kindId(), filter.fromYear(), filter.toYear(), null, null, filter.q()))
                .stream().map(AlbumDto::id).collect(Collectors.toSet());

        return trackRepository.findListed().stream()
                .filter(track -> albums.contains(track.getAlbum().getUuid()))
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public @Nullable AlbumDto album(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireUser();
        return albumRepository.findByUuid(id)
                .filter(album -> album.isListed() || caller.isEditor())
                .map(album -> toDto(album, caller))
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public List<AlbumDto> recent(final int limit) {
        final Caller caller = callerService.current();

        caller.requireUser();
        return albumRepository.findByPublishedTrueAndTrashedAtIsNullOrderByPublishedAtDesc(PageRequest.of(0, Math.clamp(limit, 1, 50)))
                .stream().map(album -> toDto(album, caller)).toList();
    }

    /**
     * USER. Listed albums about a spex whose premiere was on today's date in an earlier year, oldest first; empty when
     * Spexipedia is unavailable.
     */
    @Transactional(readOnly = true)
    public List<AlbumDto> thisDay() {
        final Caller caller = callerService.current();

        caller.requireUser();

        final Set<UUID> spex = spexService.premieredToday();

        return spex.isEmpty() ? List.of()
                : albumRepository.findListedAboutSpex(spex).stream().map(album -> toDto(album, caller)).toList();
    }

    @Transactional(readOnly = true)
    public List<CategoryDto> categories() {
        callerService.current().requireUser();

        final Map<UUID, String> names = new HashMap<>();
        final Map<UUID, Integer> counts = new HashMap<>();

        for (final Album album : albumRepository.findByPublishedTrueAndTrashedAtIsNullOrderByYearDescTitleAsc()) {
            final UUID categoryId = categoryId(album);

            if (categoryId != null) {
                names.put(categoryId, Objects.requireNonNullElse(album.mainSpex().getCategoryName(), "?"));
                counts.merge(categoryId, 1, Integer::sum);
            }
        }
        return names.entrySet().stream()
                .map(entry -> new CategoryDto(entry.getKey(), entry.getValue(), counts.get(entry.getKey())))
                .sorted(Comparator.comparing(CategoryDto::albumCount).reversed().thenComparing(CategoryDto::name))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Integer> years() {
        callerService.current().requireUser();
        return albumRepository.findByPublishedTrueAndTrashedAtIsNullOrderByYearDescTitleAsc().stream()
                .map(Album::getYear)
                .filter(Objects::nonNull)
                .distinct()
                .sorted(Comparator.reverseOrder())
                .toList();
    }

    @Transactional(readOnly = true)
    public SearchResultDto search(final String query) {
        final Caller caller = callerService.current();

        caller.requireUser();

        final String q = query.strip().toLowerCase(Locale.ROOT);

        if (q.length() < 2) {
            return new SearchResultDto(List.of(), List.of());
        }

        final String pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";

        // Spexare are found by the names Spexregister has for them, which are not stored here
        final List<UUID> spexare = new ArrayList<>(spexareDirectory == null ? List.of()
                : spexareDirectory.search(q).stream().map(nu.fgv.spexify.server.spexare.SpexareDirectory.SpexareDto::id).toList());

        if (spexare.isEmpty()) {
            // An empty list cannot be bound to IN; no spexare has the nil id
            spexare.add(new UUID(0, 0));
        }
        return new SearchResultDto(
                albumRepository.search(pattern, spexare, caller.isEditor()).stream().limit(MAX_SEARCH).map(album -> toDto(album, caller)).toList(),
                trackRepository.search(pattern, spexare, caller.isEditor(), PageRequest.of(0, MAX_SEARCH)).stream().map(this::toDto).toList());
    }

    /**
     * The tracks of some albums the caller may see, in one query for all of them: listed ones for listeners, every one
     * not in the trash for editors. An album the caller may not see has none.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<TrackDto>> tracksOf(final Collection<UUID> albumIds) {
        final Caller caller = callerService.current();
        final Map<UUID, List<TrackDto>> result = new HashMap<>();

        caller.requireUser();
        albumIds.forEach(id -> result.put(id, List.of()));
        if (albumIds.isEmpty()) {
            return result;
        }
        for (final Album album : albumRepository.findByUuidIn(albumIds)) {
            if (album.isListed() || caller.isEditor()) {
                result.put(album.getUuid(), album.getTracks().stream()
                        .filter(track -> caller.isEditor() ? !track.isTrashed() : track.isListed())
                        .map(this::toDto)
                        .toList());
            }
        }
        return result;
    }

    // ---------------------------------------------------------------------------------------------------- albums

    @Transactional(readOnly = true)
    public List<TrackRefDto> spexTracks(final List<UUID> spexIds) {
        final Caller caller = callerService.current();

        if (!caller.isSpexflixService() && !caller.isEditor()) {
            throw new AccessDeniedException("SPEXFLIX or EDITOR required");
        }
        return spexIds.isEmpty() ? List.of()
                : trackRepository.findListedBySpex(Set.copyOf(spexIds)).stream().map(CatalogService::toRef).toList();
    }

    @Transactional(readOnly = true)
    public List<TrackRefDto> tracksByIds(final Collection<UUID> ids) {
        final Caller caller = callerService.current();

        if (!caller.isSpexflixService() && !caller.isUser()) {
            throw new AccessDeniedException("SPEXFLIX or USER required");
        }
        return trackRepository.findByUuidIn(ids).stream().filter(Track::isListed).map(CatalogService::toRef).toList();
    }

    /**
     * ARCHIVE. The listed tracks that are recordings of the numbers, for Spexarkivet's pages about them.
     */
    @Transactional(readOnly = true)
    public List<NumberTrackDto> archiveTracks(final List<UUID> numberIds) {
        if (!callerService.current().isArchiveService()) {
            throw new AccessDeniedException("ARCHIVE required");
        }

        final List<UUID> numbers = numberIds.subList(0, Math.min(numberIds.size(), MAX_NUMBERS));

        return numbers.isEmpty() ? List.of() : trackRepository.findListedByNumber(numbers).stream()
                .map(track -> new NumberTrackDto(Objects.requireNonNull(track.getNumberId()), track.getUuid(), track.getTitle(),
                        track.getAlbum().getUuid(), track.getAlbum().getTitle()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TrackDto> tracksByNavidromeIds(final List<String> ids) {
        callerService.current().requireUser();

        final Map<String, Track> byId = trackRepository.findByNavidromeIdIn(ids).stream()
                .filter(Track::isListed)
                .collect(Collectors.toMap(Track::getNavidromeId, track -> track, (a, _) -> a));

        return ids.stream().map(byId::get).filter(Objects::nonNull).map(this::toDto).toList();
    }

    /**
     * Listed albums by Navidrome's ids, in the given order, for what the caller played.
     */
    @Transactional(readOnly = true)
    public List<AlbumDto> albumsByNavidromeIds(final List<String> ids) {
        final Caller caller = callerService.current();

        caller.requireUser();

        final Map<String, Album> byId = albumRepository.findByNavidromeIdIn(ids).stream()
                .filter(Album::isListed)
                .collect(Collectors.toMap(Album::getNavidromeId, album -> album, (a, _) -> a));

        return ids.stream().distinct().map(byId::get).filter(Objects::nonNull).map(album -> toDto(album, caller)).toList();
    }

    @Transactional(readOnly = true)
    public TrashDto trash() {
        final Caller caller = callerService.current();

        caller.requireEditor();
        return new TrashDto(
                albumRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream().map(album -> toDto(album, caller)).toList(),
                trackRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream()
                        .filter(track -> !track.getAlbum().isTrashed())
                        .map(this::toDto).toList());
    }

    /**
     * A track the caller may play or download: listed for listeners, any for editors.
     */
    @Transactional(readOnly = true)
    public Track playableTrack(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireUser();

        final Track track = trackRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.track.notFound", id));

        if (!track.isListed() && !caller.isEditor()) {
            throw new ResourceNotFoundException("error.track.notFound", id);
        }
        if (!track.hasAudio()) {
            throw new ResourceNotFoundException("error.track.noAudio", id);
        }
        track.getAlbum().getTitle();
        return track;
    }

    /**
     * A track the caller may play, or null: listed for listeners, any but trashed for editors.
     */
    @Transactional(readOnly = true)
    public @Nullable TrackDto trackDto(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireUser();
        return trackRepository.findByUuid(id)
                .filter(track -> caller.isEditor() ? !track.isTrashed() && !track.getAlbum().isTrashed() : track.isListed())
                .map(this::toDto)
                .orElse(null);
    }

    /**
     * A track behind a signed link, which was checked against its caller when it was signed; there is no caller now.
     */
    @Transactional(readOnly = true)
    public Track linkedTrack(final UUID id) {
        final Track track = trackRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.track.notFound", id));

        track.getAlbum().getTitle();
        return track;
    }

    /**
     * An album behind a signed link, with its tracks; see {@link #linkedTrack}.
     */
    @Transactional(readOnly = true)
    public Album linkedAlbumWithTracks(final UUID id) {
        final Album album = albumRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));

        album.getTracks().size();
        return album;
    }

    /**
     * An album behind a signed link, without its tracks.
     */
    @Transactional(readOnly = true)
    public Album linkedAlbum(final UUID id) {
        final Album album = albumRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));

        album.getSpex().size();
        return album;
    }

    /**
     * An album the caller may see, with its spex loaded but not its tracks.
     */
    @Transactional(readOnly = true)
    public Album visibleAlbum(final UUID id) {
        final Album album = visibleAlbum(id, callerService.current());

        album.getSpex().size();
        return album;
    }

    /**
     * An album the caller may see, with its spex and tracks loaded.
     */
    @Transactional(readOnly = true)
    public Album visibleAlbumWithTracks(final UUID id) {
        final Album album = visibleAlbum(id, callerService.current());

        album.getSpex().size();
        album.getTracks().size();
        return album;
    }

    @Transactional
    public AlbumDto albumCreate(final AlbumInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = new Album();

        apply(album, input);
        albumRepository.save(album);
        auditService.record("CREATE", "ALBUM", album.getUuid(), StoredText.of("audit.album.create", album.getTitle()));
        return toDto(album, caller);
    }

    @Transactional
    public AlbumDto albumUpdate(final UUID id, final AlbumInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(id);

        apply(album, input);
        place(album);
        auditService.record("UPDATE", "ALBUM", album.getUuid(), StoredText.of("audit.album.update", album.getTitle()));
        return toDto(album, caller);
    }

    private void apply(final Album album, final AlbumInput input) {
        final List<UUID> ids = input.spexIds() == null ? List.of() : input.spexIds().stream().distinct().toList();
        final Map<UUID, SpexRef> current = album.getSpex().stream()
                .filter(ref -> ref.getTitle() != null)
                .collect(Collectors.toMap(SpexRef::getId, Function.identity(), (a, _) -> a));
        final List<SpexRef> refs = new ArrayList<>();

        if (ids.size() > MAX_SPEX) {
            throw new BadRequestException("error.album.tooManySpex", MAX_SPEX);
        }
        for (final UUID id : ids) {
            SpexRef ref = current.get(id);

            if (ref == null) {
                ref = new SpexRef();
                spexService.copy(spexService.byId(id), ref);
            }
            refs.add(ref);
        }
        album.getSpex().clear();
        album.getSpex().addAll(refs);

        final SpexRef main = album.mainSpex();
        final String title = StringUtils.hasText(input.title()) ? input.title().strip()
                : main != null && main.getTitle() != null ? main.getTitle() : null;

        if (title == null) {
            throw new BadRequestException("error.album.titleRequired");
        }
        album.setTitle(limit(title));
        album.setYear(input.year() != null ? input.year() : main != null ? main.getYear() : null);
        album.setKind(input.kindId() == null && album.getKind() != null ? album.getKind() : kindService.kindOrDefault(input.kindId()));
        album.setDescription(StringUtils.hasText(input.description()) ? input.description().strip() : null);
        album.setCatalogueNumber(text(input.catalogueNumber(), 50));
        if (mediumService != null) {
            album.setMedium(mediumService.mediumOrNone(input.mediumId()));
        }
        album.setReleased(partialDate(input.released()));
        album.setRecorded(partialDate(input.recorded()));
        album.setConductor(text(input.conductor(), MAX_TITLE));
    }

    private static @Nullable String text(final @Nullable String value, final int max) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        if (value.strip().length() > max) {
            throw new BadRequestException("error.album.fieldTooLong");
        }
        return value.strip();
    }

    /**
     * A date as precise as known: a year, a year and month, or a whole date.
     */
    static @Nullable String partialDate(final @Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        final String date = value.strip();

        if (!date.matches("\\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\\d|3[01]))?)?")) {
            throw new BadRequestException("error.album.date");
        }
        return date;
    }

    // ---------------------------------------------------------------------------------------------------- tracks

    @Transactional
    public AlbumDto albumPublish(final UUID id, final boolean published) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(id);

        publish(album, published);
        return toDto(album, caller);
    }

    private void publish(final Album album, final boolean published) {
        album.setPublished(published);
        if (published && album.getPublishedAt() == null) {
            album.setPublishedAt(clock.instant());
        }
        place(album);
        auditService.record(published ? "PUBLISH" : "UNPUBLISH", "ALBUM", album.getUuid(),
                StoredText.of(published ? "audit.album.publish" : "audit.album.unpublish", album.getTitle()));
    }

    /**
     * EDITOR. The unpublished albums outside the trash, newest first, which {@link BulkPublisher} publishes when it is
     * given no ids.
     */
    @Transactional(readOnly = true)
    public List<UUID> unpublishedAlbumIds() {
        callerService.current().requireEditor();
        return albumRepository.findByPublishedFalseAndTrashedAtIsNullOrderByYearDescTitleAsc().stream().map(Album::getUuid).toList();
    }

    /**
     * EDITOR. Publishes the album as {@link #albumPublish} does, in a transaction of its own, when it is unpublished and
     * not in the trash; returns whether it was published. Unknown albums are left out.
     */
    @Transactional
    public boolean albumPublishIfUnpublished(final UUID id) {
        callerService.current().requireEditor();

        final Album album = albumRepository.findByUuid(id).orElse(null);

        if (album == null || album.isPublished() || album.isTrashed()) {
            return false;
        }
        publish(album, true);
        return true;
    }

    @Transactional
    public AlbumDto albumTrash(final UUID id, final boolean trashed) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = albumRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));

        album.setTrashedAt(trashed ? clock.instant() : null);
        place(album);
        auditService.record(trashed ? "TRASH" : "RESTORE", "ALBUM", album.getUuid(),
                StoredText.of(trashed ? "audit.album.trash" : "audit.album.restore", album.getTitle()));
        return toDto(album, caller);
    }

    @Transactional
    public void albumDelete(final UUID id) {
        callerService.current().requireAdmin();

        final Album album = albumRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));

        if (!album.isTrashed()) {
            throw new BadRequestException("error.album.notTrashed");
        }
        deleteAlbum(album);
    }

    private void deleteAlbum(final Album album) {
        final boolean wasInMusic = album.getTracks().stream().anyMatch(track -> track.getLocation() == Location.MUSIC);

        storage.deleteAlbumAfterCommit(album);
        auditService.record("DELETE", "ALBUM", album.getUuid(), StoredText.of("audit.album.delete", album.getTitle()));
        albumRepository.delete(album);
        if (wasInMusic) {
            scanner.requestScan();
        }
    }

    /**
     * Sets the album's own cover from an uploaded image.
     */
    @Transactional
    public AlbumDto albumCover(final UUID id, final byte[] content, final String extension) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(id);
        final String oldExtension = album.getCoverExtension();

        album.setCoverExtension(extension);
        try {
            storage.replaceCover(album, oldExtension, content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        place(album);
        auditService.record("UPDATE", "ALBUM", album.getUuid(), StoredText.of("audit.album.replaceCover", album.getTitle()));
        return toDto(album, caller);
    }

    /**
     * EDITOR. The back of a record's sleeve, for the discography; null removes it.
     */
    @Transactional
    public AlbumDto albumBackCover(final UUID id, final byte @Nullable [] content, final @Nullable String extension) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(id);
        final String oldExtension = album.getBackCoverExtension();

        if (content == null && oldExtension == null) {
            return toDto(album, caller);
        }
        album.setBackCoverExtension(content == null ? null : extension);
        try {
            storage.replaceBackCover(album, oldExtension, content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        auditService.record("UPDATE", "ALBUM", album.getUuid(),
                StoredText.of(content == null ? "audit.album.removeBack" : "audit.album.replaceBack", album.getTitle()));
        return toDto(album, caller);
    }

    @Transactional
    public AlbumDto albumCoverRemove(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(id);

        final String oldExtension = album.getCoverExtension();

        if (oldExtension != null) {
            album.setCoverExtension(null);
            try {
                storage.replaceCover(album, oldExtension, null);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            place(album);
            auditService.record("UPDATE", "ALBUM", album.getUuid(), StoredText.of("audit.album.removeCover", album.getTitle()));
        }
        return toDto(album, caller);
    }

    @Transactional
    public AlbumDto tracksReorder(final UUID albumId, final List<UUID> trackIds) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(albumId);
        final Map<UUID, Track> tracks = album.getTracks().stream().collect(Collectors.toMap(Track::getUuid, track -> track));
        final Map<Integer, Integer> numbers = new LinkedHashMap<>();

        if (!tracks.keySet().containsAll(trackIds) || Set.copyOf(trackIds).size() != trackIds.size()) {
            throw new BadRequestException("error.album.reorder");
        }
        for (final UUID trackId : trackIds) {
            final Track track = tracks.get(trackId);

            track.setTrackNumber(numbers.merge(track.getDiscNumber(), 1, Integer::sum));
        }
        album.getTracks().sort(Comparator.comparingInt(Track::getDiscNumber).thenComparingInt(Track::getTrackNumber));
        place(album);
        auditService.record("UPDATE", "ALBUM", album.getUuid(), StoredText.of("audit.album.reorder", album.getTitle()));
        return toDto(album, caller);
    }

    @Transactional
    public TrackDto trackCreate(final UUID albumId, final String uploadId) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Album album = editableAlbum(albumId);
        final PreparedAudio audio = prepare(uploadId, caller);
        final Track track = new Track();
        final int nextNumber = album.getTracks().stream().filter(t -> !t.isTrashed()).mapToInt(Track::getTrackNumber).max().orElse(0) + 1;
        final String fileName = uploadService.fileName(uploadId);

        track.setAlbum(album);
        track.setTitle(limit(Objects.requireNonNullElse(audio.probe().tag("title"), titleFromFileName(fileName))));
        track.setTrackNumber(parseNumber(audio.probe().tag("track", "tracknumber"), nextNumber));
        track.setDiscNumber(parseNumber(audio.probe().tag("disc", "discnumber"), 1));
        track.setPeopleOf(CreditKind.PERFORMER, namedPeople(CreditKind.PERFORMER, audio.probe().tag("artist")));
        track.setLyrics(audio.probe().tag("lyrics", "unsyncedlyrics"));
        track.setPeopleOf(CreditKind.LYRICS_AUTHOR, namedPeople(CreditKind.LYRICS_AUTHOR, audio.probe().tag("lyricist")));
        // A track added to a published album waits for its own publishing
        track.setPublished(!album.isPublished());
        setAudio(track, audio);
        track.setLocation(Location.UNPUBLISHED);
        trackRepository.save(track);
        try {
            storage.storeNew(audio.file(), track, storage.uploadFile(uploadId));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        uploadService.release(uploadId);
        album.getTracks().add(track);
        place(album);
        auditService.record("CREATE", "TRACK", track.getUuid(), StoredText.of("audit.track.upload", track.getTitle(), album.getTitle()));
        return toDto(track);
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    @Transactional
    public TrackDto trackReplaceAudio(final UUID id, final String uploadId) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Track track = track(id);
        final PreparedAudio audio = prepare(uploadId, caller);
        final boolean wasInMusic = track.getLocation() == Location.MUSIC;
        final boolean first = !track.hasAudio();
        final Path old = first ? null : storage.trackFile(track);

        setAudio(track, audio);
        try {
            if (old == null) {
                track.setLocation(Location.UNPUBLISHED);
                storage.storeNew(audio.file(), track, storage.uploadFile(uploadId));
            } else {
                storage.replace(audio.file(), track, old, storage.uploadFile(uploadId));
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        uploadService.release(uploadId);
        track.setTagsHash(null);
        place(track.getAlbum());
        if (wasInMusic) {
            scanner.requestScan();
        }
        auditService.record("UPDATE", "TRACK", track.getUuid(),
                StoredText.of(first ? "audit.track.uploadAudio" : "audit.track.replaceAudio", track.getTitle()));
        return toDto(track);
    }

    @Transactional
    public TrackDto trackUpdate(final UUID id, final TrackInput input) {
        callerService.current().requireEditor();

        final Track track = track(id);

        if (!StringUtils.hasText(input.title()) || input.trackNumber() < 1 || input.discNumber() < 1) {
            throw new BadRequestException("error.track.invalid");
        }
        track.setTitle(limit(input.title().strip()));
        track.setDiscNumber(input.discNumber());
        track.setTrackNumber(input.trackNumber());
        if (input.performers() != null) {
            track.setPeopleOf(CreditKind.PERFORMER, toPeople(CreditKind.PERFORMER, input.performers()));
        }
        track.setSide(blankToNull(input.side()));
        // A number's melody and credits are Spexipedia's
        if (track.getNumberId() == null) {
            track.setMelody(blankToNull(input.melody()));
            if (input.lyricsAuthors() != null) {
                track.setPeopleOf(CreditKind.LYRICS_AUTHOR, toPeople(CreditKind.LYRICS_AUTHOR, input.lyricsAuthors()));
            }
            if (input.arrangers() != null) {
                track.setPeopleOf(CreditKind.ARRANGER, toPeople(CreditKind.ARRANGER, input.arrangers()));
            }
        }
        setLyrics(track, input.lyrics(), input.lyricsSynced());
        place(track.getAlbum());
        auditService.record("UPDATE", "TRACK", track.getUuid(), StoredText.of("audit.track.update", track.getTitle()));
        return toDto(track);
    }

    /**
     * EDITOR. A track without audio, for the discography of a record that is not digitised yet; its audio can be
     * uploaded later ({@link #trackReplaceAudio}).
     */
    @Transactional
    public TrackDto trackAdd(final UUID albumId, final TrackInput input) {
        callerService.current().requireEditor();

        final Album album = editableAlbum(albumId);
        final Track track = new Track();

        if (!StringUtils.hasText(input.title()) || input.trackNumber() < 1 || input.discNumber() < 1) {
            throw new BadRequestException("error.track.invalid");
        }
        track.setAlbum(album);
        track.setTitle(limit(input.title().strip()));
        track.setDiscNumber(input.discNumber());
        track.setTrackNumber(input.trackNumber());
        track.setSide(blankToNull(input.side()));
        track.setMelody(blankToNull(input.melody()));
        track.setPeopleOf(CreditKind.PERFORMER, toPeople(CreditKind.PERFORMER, Objects.requireNonNullElse(input.performers(), List.of())));
        track.setPeopleOf(CreditKind.LYRICS_AUTHOR, toPeople(CreditKind.LYRICS_AUTHOR, Objects.requireNonNullElse(input.lyricsAuthors(), List.of())));
        track.setPeopleOf(CreditKind.ARRANGER, toPeople(CreditKind.ARRANGER, Objects.requireNonNullElse(input.arrangers(), List.of())));
        track.setLyrics(StringUtils.hasText(input.lyrics()) ? input.lyrics() : null);
        track.setLyricsSynced(StringUtils.hasText(input.lyrics()) && input.lyricsSynced());
        track.setPublished(!album.isPublished());
        track.setLocation(Location.UNPUBLISHED);
        trackRepository.save(track);
        album.getTracks().add(track);
        album.getTracks().sort(Comparator.comparingInt(Track::getDiscNumber).thenComparingInt(Track::getTrackNumber));
        auditService.record("CREATE", "TRACK", track.getUuid(), StoredText.of("audit.track.createSilent", track.getTitle(), album.getTitle()));
        return toDto(track);
    }

    private void setLyrics(final Track track, final @Nullable String lyrics, final boolean synced) {
        final String before = track.getLyrics();
        final boolean beforeSynced = track.isLyricsSynced();

        track.setLyrics(StringUtils.hasText(lyrics) ? lyrics : null);
        track.setLyricsSynced(StringUtils.hasText(lyrics) && synced);
        if (lyricsHistory != null) {
            lyricsHistory.changed(track, before, beforeSynced);
        }
    }

    /**
     * EDITOR. Changes the lyrics alone, writes them beside the file and keeps the earlier version in the history.
     */
    @Transactional
    public TrackDto trackSetLyrics(final UUID id, final @Nullable String lyrics, final boolean synced) {
        callerService.current().requireEditor();

        final Track track = track(id);

        setLyrics(track, lyrics, synced);
        place(track.getAlbum());
        auditService.record("UPDATE", "TRACK", track.getUuid(), StoredText.of("audit.track.lyrics", track.getTitle()));
        return toDto(track);
    }

    /**
     * A track that is not in the trash, for other services that have checked the caller.
     */
    @Transactional(readOnly = true)
    public Track editableTrack(final UUID id) {
        final Track track = track(id);

        track.getAlbum().getTitle();
        return track;
    }

    /**
     * EDITOR. Links the track to a number in Spexipedia of one of its album's spex, or unlinks it (null).
     */
    @Transactional
    public TrackDto trackSetNumber(final UUID id, final @Nullable UUID numberId) {
        callerService.current().requireEditor();

        final Track track = track(id);

        if (numberId == null) {
            track.setNumberId(null);
            track.setNumberTitle(null);
            track.setNumberKindId(null);
        } else {
            final nu.fgv.spexify.server.spex.NumberDto number = spexService.number(numberId);
            final Set<UUID> spex = track.getAlbum().getSpex().stream()
                    .flatMap(ref -> java.util.stream.Stream.of(ref.getId(), ref.familyId())).collect(Collectors.toSet());

            // A revival's album may have its original's numbers
            if (number.spexId() == null || !spex.contains(number.spexId())) {
                throw new BadRequestException("error.track.numberNotOfAlbum");
            }
            track.setNumberId(number.id());
            track.setNumberTitle(number.title());
            track.setNumberKindId(number.kindId());
            // The number's melody and credits replace the track's own
            track.setMelody(null);
            track.setPeopleOf(CreditKind.LYRICS_AUTHOR, List.of());
            track.setPeopleOf(CreditKind.ARRANGER, List.of());
        }
        auditService.record("UPDATE", "TRACK", track.getUuid(),
                numberId == null ? StoredText.of("audit.track.unlinkNumber", track.getTitle())
                        : StoredText.of("audit.track.linkNumber", track.getTitle(), track.getNumberTitle()));
        return toDto(track);
    }

    @Transactional
    public TrackDto trackPublish(final UUID id, final boolean published) {
        callerService.current().requireEditor();

        final Track track = track(id);

        publish(track, published);
        return toDto(track);
    }

    private void publish(final Track track, final boolean published) {
        track.setPublished(published);
        place(track.getAlbum());
        auditService.record(published ? "PUBLISH" : "UNPUBLISH", "TRACK", track.getUuid(),
                StoredText.of(published ? "audit.track.publish" : "audit.track.unpublish", track.getTitle()));
    }

    /**
     * EDITOR. Unpublished tracks of published albums, neither in the trash, by album: tracks that wait for their own
     * publishing, such as those an import added to an album that was already published. Tracks of unpublished albums
     * are published with their album.
     */
    @Transactional(readOnly = true)
    public List<TrackDto> unpublishedTracks() {
        callerService.current().requireEditor();
        return trackRepository.findWaitingToBePublished().stream().map(this::toDto).toList();
    }

    /**
     * EDITOR. The ids of {@link #unpublishedTracks}, which {@link BulkPublisher} publishes when it is given no ids.
     */
    @Transactional(readOnly = true)
    public List<UUID> unpublishedTrackIds() {
        callerService.current().requireEditor();
        return trackRepository.findWaitingToBePublished().stream().map(Track::getUuid).toList();
    }

    /**
     * EDITOR. Publishes the track as {@link #trackPublish} does, in a transaction of its own, when it is unpublished,
     * its album published and neither in the trash; returns whether it was published. Unknown tracks are left out.
     */
    @Transactional
    public boolean trackPublishIfWaiting(final UUID id) {
        callerService.current().requireEditor();

        final Track track = trackRepository.findByUuid(id).orElse(null);

        if (track == null || !waitsToBePublished(track)) {
            return false;
        }
        publish(track, true);
        return true;
    }

    private static boolean waitsToBePublished(final Track track) {
        return !track.isPublished() && !track.isTrashed() && track.getAlbum().isPublished() && !track.getAlbum().isTrashed();
    }

    @Transactional
    public TrackDto trackTrash(final UUID id, final boolean trashed) {
        callerService.current().requireEditor();

        final Track track = trackRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.track.notFound", id));

        track.setTrashedAt(trashed ? clock.instant() : null);
        place(track.getAlbum());
        auditService.record(trashed ? "TRASH" : "RESTORE", "TRACK", track.getUuid(),
                StoredText.of(trashed ? "audit.track.trash" : "audit.track.restore", track.getTitle()));
        return toDto(track);
    }

    @Transactional
    public void trackDelete(final UUID id) {
        callerService.current().requireAdmin();

        final Track track = trackRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.track.notFound", id));

        if (!track.isTrashed()) {
            throw new BadRequestException("error.track.notTrashed");
        }
        deleteTrack(track);
    }

    private void deleteTrack(final Track track) {
        storage.deleteAfterCommit(track);
        auditService.record("DELETE", "TRACK", track.getUuid(), StoredText.of("audit.track.delete", track.getTitle()));
        track.getAlbum().getTracks().remove(track);
        trackRepository.delete(track);
    }

    @Transactional
    public void trashEmpty() {
        callerService.current().requireAdmin();
        for (final Track track : trackRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()) {
            if (!track.getAlbum().isTrashed()) {
                deleteTrack(track);
            }
        }
        for (final Album album : albumRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()) {
            deleteAlbum(album);
        }
    }

    // ------------------------------------------------------------------------------------- the import API

    /**
     * EDITOR (an import, Spexipedia's docs/content-import.md, section 4). A track from a file received through the import
     * API, prepared as an upload is (WAV to FLAC, loudness), with its fields and number given; an existing track gets the
     * fields, and the file when its content differs. A track added to a published album waits for its own publishing.
     * In a dry run only the file is probed.
     */
    @Transactional
    public @Nullable UUID trackImport(final UUID albumId, final @Nullable UUID existing, final Path source, final String fileName,
                                      final TrackInput input, final @Nullable UUID numberId, final boolean dryRun) {
        final Caller caller = callerService.current();

        caller.requireEditor();
        if (dryRun) {
            audioProbe.probe(source).orElseThrow(() -> new BadRequestException("error.upload.notAudio"));
            return null;
        }

        final Album album = editableAlbum(albumId);
        final Track track = existing == null ? new Track() : track(existing);

        try {
            final String checksum = AudioPreparer.checksum(source);

            if (existing == null || !checksum.equals(track.getSourceChecksum())) {
                final Path staged = storage.uploadFile("import-" + Uuids.v7() + "." + extension(fileName));

                Files.createDirectories(staged.getParent());
                Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);

                final PreparedAudio audio = audioPreparer.prepare(staged);

                if (existing == null) {
                    track.setAlbum(album);
                    track.setTitle(limit(input.title().strip()));
                    track.setPublished(!album.isPublished());
                    setAudio(track, audio);
                    track.setLocation(Location.UNPUBLISHED);
                    track.setSourceChecksum(checksum);
                    trackRepository.save(track);
                    storage.storeNew(audio.file(), track, staged);
                    album.getTracks().add(track);
                } else if (!track.hasAudio()) {
                    // A track of the discography gets its first audio
                    setAudio(track, audio);
                    track.setSourceChecksum(checksum);
                    track.setLocation(Location.UNPUBLISHED);
                    storage.storeNew(audio.file(), track, staged);
                } else {
                    final Path old = storage.trackFile(track);

                    setAudio(track, audio);
                    track.setSourceChecksum(checksum);
                    storage.replace(audio.file(), track, old, staged);
                    track.setTagsHash(null);
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        trackUpdate(track.getUuid(), input);
        if (numberId != null) {
            trackSetNumber(track.getUuid(), numberId);
        }
        auditService.record(existing == null ? "CREATE" : "UPDATE", "TRACK", track.getUuid(),
                StoredText.of("audit.track.import", track.getTitle(), album.getTitle()));
        return track.getUuid();
    }

    private static String extension(final String fileName) {
        final int dot = fileName.lastIndexOf('.');

        return dot < 0 ? "bin" : fileName.substring(dot + 1).toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /**
     * EDITOR (an import). The album's cover from a file received through the import API, its type read from the content
     * as for an upload ({@link Covers}).
     */
    @Transactional
    public void albumImportCover(final UUID albumId, final Path file) {
        try {
            final Covers.Cover cover = Covers.of(Files.readAllBytes(file));

            albumCover(albumId, cover.content(), cover.extension());
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Transactional
    public void albumImportBackCover(final UUID albumId, final Path file) {
        try {
            final Covers.Cover cover = Covers.of(Files.readAllBytes(file));

            albumBackCover(albumId, cover.content(), cover.extension());
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * IMPORT (as EDITOR). A track of the discography without audio, created or updated; an existing track keeps the
     * audio it has. Null in a dry run.
     */
    @Transactional
    public @Nullable UUID trackImportWithoutAudio(final UUID albumId, final @Nullable UUID existing, final TrackInput input,
                                                  final @Nullable UUID numberId, final boolean dryRun) {
        callerService.current().requireEditor();
        if (dryRun) {
            return null;
        }

        final UUID id = existing == null ? trackAdd(albumId, input).id() : trackUpdate(existing, input).id();

        if (numberId != null) {
            trackSetNumber(id, numberId);
        }
        auditService.record(existing == null ? "CREATE" : "UPDATE", "TRACK", id, StoredText.of("audit.track.importSilent", input.title()));
        return id;
    }

    /**
     * The optimistic-lock version of an album or a track, or null when it is gone.
     */
    @Transactional(readOnly = true)
    public @Nullable Long recordVersion(final UUID id) {
        return albumRepository.findByUuid(id).map(Album::getVersion)
                .or(() -> trackRepository.findByUuid(id).map(Track::getVersion))
                .orElse(null);
    }

    /**
     * EDITOR (an import's forget). Deletes an imported album or track that nobody has published; returns whether it
     * was deleted.
     */
    @Transactional
    public boolean forget(final UUID id) {
        callerService.current().requireEditor();

        final Album album = albumRepository.findByUuid(id).orElse(null);

        if (album != null) {
            if (album.isPublished()) {
                return false;
            }
            deleteAlbum(album);
            return true;
        }

        final Track track = trackRepository.findByUuid(id).orElse(null);

        if (track == null || track.getAlbum().isPublished() && track.isPublished()) {
            return false;
        }
        track.getAlbum().getTracks().remove(track);
        storage.deleteAfterCommit(track);
        trackRepository.delete(track);
        auditService.record("DELETE", "TRACK", id, StoredText.of("audit.track.forgetImported", track.getTitle()));
        return true;
    }

    private PreparedAudio prepare(final String uploadId, final Caller caller) {
        try {
            return audioPreparer.prepare(uploadService.claim(uploadId, caller));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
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

    private Album visibleAlbum(final UUID id, final Caller caller) {
        caller.requireUser();
        return albumRepository.findByUuid(id)
                .filter(album -> album.isListed() || caller.isEditor())
                .orElseThrow(() -> new ResourceNotFoundException("error.album.notFound", id));
    }

    private Track track(final UUID id) {
        final Track track = trackRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.track.notFound", id));

        if (track.isTrashed() || track.getAlbum().isTrashed()) {
            throw new BadRequestException("error.track.trashed");
        }
        return track;
    }

    AlbumDto toDto(final Album album, final Caller caller) {
        final List<Track> tracks = album.getTracks().stream()
                .filter(track -> caller.isEditor() ? !track.isTrashed() : track.isListed())
                .toList();
        return new AlbumDto(album.getUuid(), album.getTitle(), album.getYear(), AlbumKindService.toDto(album.getKind()),
                album.getDescription(),
                album.getSpex().stream().map(spex -> new AlbumSpexDto(spex.getId(), spex.getTitle(), spex.getYear(),
                        spex.getRevival(), spex.getParentId(), spex.familyId(), spex.getCategoryId(), spex.getCategoryName())).toList(),
                album.getCoverExtension() != null, album.isPublished(), album.getPublishedAt(), album.getTrashedAt(),
                album.getNavidromeId(), tracks.size(), tracks.stream().mapToLong(Track::getDurationMs).sum(),
                album.getCreatedAt(), album.getLastModifiedAt(), album.getCatalogueNumber(),
                album.getMedium() == null ? null : AlbumMediumService.toDto(album.getMedium()), album.getReleased(),
                album.getRecorded(), album.getConductor(), album.getBackCoverExtension() != null,
                (int) tracks.stream().filter(Track::hasAudio).count());
    }

    TrackDto toDto(final Track track) {
        final Loudness loudness = track.loudness();
        final Loudness album = loudness == null || !track.isListed() ? null : track.albumLoudness();
        final nu.fgv.spexify.server.spex.NumberCredits.Info number = numberInfo(track);
        final boolean fromNumber = track.getNumberId() != null;
        final List<CatalogDtos.PersonDto> people = people(track);

        return new TrackDto(track.getUuid(), track.getAlbum().getUuid(), track.getAlbum().getTitle(),
                track.getDiscNumber(), track.getTrackNumber(), track.getTitle(), TrackPeople.joined(people, CreditKind.PERFORMER),
                fromNumber ? (number == null ? null : number.melody()) : track.getMelody(),
                TrackPeople.joined(people, CreditKind.LYRICS_AUTHOR), TrackPeople.joined(people, CreditKind.ARRANGER),
                track.getLyrics(), track.isLyricsSynced(),
                track.getFileFormat(), track.getFileSize(), track.getDurationMs(), track.getBitrate(), track.isPublished(),
                track.isListed(), track.getTrashedAt(), track.getNavidromeId(), track.hasAudio() && !storage.exists(track),
                loudness == null ? null : new ReplayGainDto(loudness.gainDb(), loudness.peakAmplitude(),
                        album == null ? null : album.gainDb(), album == null ? null : album.peakAmplitude()),
                track.getNumberId(), track.getNumberTitle(), track.getNumberKindId(), track.getSide(), track.hasAudio(),
                fromNumber, number == null ? List.of() : number.credits().stream()
                .map(credit -> new CatalogDtos.TrackCreditDto(credit.kindId(), credit.kindNameSv(), credit.kindNameEn(),
                        credit.spexareId(), credit.name()))
                .toList(), people);
    }

    /**
     * The number's credits for a track that is a recording of one, from Spexipedia; null for other tracks, or when
     * Spexipedia cannot say.
     */
    nu.fgv.spexify.server.spex.NumberCredits.@Nullable Info numberInfo(final Track track) {
        return track.getNumberId() == null || numberCredits == null ? null : numberCredits.of(track.getNumberId());
    }


}
