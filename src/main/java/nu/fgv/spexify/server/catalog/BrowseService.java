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

import nu.fgv.spexify.server.catalog.CatalogDtos.CreditDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.PersonDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackDto;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Browsing the listed tracks by who and what they are credited to, and radio: tracks that go with a track or an album.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class BrowseService {

    private static final Pattern SEPARATORS = Pattern.compile("\\s*(?:[,;/&])\\s*");
    private static final Pattern ORIGINAL_ARTIST = Pattern.compile("\\(([^()]+)\\)\\s*$");
    private static final int MAX_RADIO = 200;

    private final TrackRepository trackRepository;
    private final CatalogService catalogService;
    private final CallerService callerService;
    private final RandomGenerator random;

    BrowseService(final TrackRepository trackRepository, final CatalogService catalogService, final CallerService callerService,
                  final RandomGenerator random) {
        this.trackRepository = trackRepository;
        this.catalogService = catalogService;
        this.callerService = callerService;
        this.random = random;
    }

    @Autowired
    public BrowseService(final TrackRepository trackRepository, final CatalogService catalogService, final CallerService callerService) {
        this(trackRepository, catalogService, callerService, new Random());
    }

    /**
     * The credits of the number a track is a recording of; set by Spring, absent in some unit tests.
     */
    private nu.fgv.spexify.server.spex.@Nullable NumberCredits numberCredits;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNumberCredits(final nu.fgv.spexify.server.spex.NumberCredits numberCredits) {
        this.numberCredits = numberCredits;
    }

    /**
     * Spexregister's spexare, whom tracks credit by id; set by Spring, absent in some unit tests.
     */
    private nu.fgv.spexify.server.spexare.@Nullable SpexareDirectory spexareDirectory;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSpexareDirectory(final nu.fgv.spexify.server.spexare.SpexareDirectory spexareDirectory) {
        this.spexareDirectory = spexareDirectory;
    }

    /**
     * Who and what a track is credited to, by kind, without blanks or duplicates: its people ({@link TrackPeople}),
     * leaving out spexare without a name, and the melody and its original artist as written. A track that is a
     * recording of a Spexipedia number has the number's melody, lyrics authors and arrangers; its performers are its
     * own.
     */
    Map<CreditKind, List<PersonDto>> credited(final Track track) {
        final Map<CreditKind, List<PersonDto>> result = new EnumMap<>(CreditKind.class);
        final String melody;

        if (track.getNumberId() != null) {
            final nu.fgv.spexify.server.spex.NumberCredits.Info info = numberCredits == null ? null : numberCredits.of(track.getNumberId());

            melody = info == null ? null : info.melody();
        } else {
            melody = track.getMelody();
        }
        for (final CreditKind kind : CreditKind.values()) {
            result.put(kind, new ArrayList<>());
        }
        for (final PersonDto person : TrackPeople.of(track, numberCredits, spexareDirectory)) {
            if (person.name() != null && result.get(person.kind()).stream().noneMatch(other -> key(other).equals(key(person)))) {
                result.get(person.kind()).add(person);
            }
        }
        if (StringUtils.hasText(melody)) {
            result.get(CreditKind.MELODY).add(new PersonDto(CreditKind.MELODY, melody.strip(), null));
        }
        originalArtist(melody).forEach(name -> result.get(CreditKind.ORIGINAL_ARTIST).add(new PersonDto(CreditKind.ORIGINAL_ARTIST, name, null)));
        return result;
    }

    /**
     * Who is the same: a spexare by id, anyone else by name without regard to case.
     */
    static String key(final PersonDto person) {
        return person.spexareId() != null ? "s:" + person.spexareId() : "n:" + key(Objects.requireNonNull(person.name()));
    }

    public static List<String> split(final @Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return List.of();
        }

        final Set<String> seen = new HashSet<>();
        final List<String> names = new ArrayList<>();

        for (final String part : SEPARATORS.split(value.strip())) {
            final String name = part.strip();

            if (!name.isEmpty() && seen.add(key(name))) {
                names.add(name);
            }
        }
        return names;
    }

    static List<String> originalArtist(final @Nullable String melody) {
        if (!StringUtils.hasText(melody)) {
            return List.of();
        }

        final Matcher matcher = ORIGINAL_ARTIST.matcher(melody.strip());

        return matcher.find() ? split(matcher.group(1)) : List.of();
    }

    private static String key(final String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * How well a track goes with the seed: the same melody counts most, then the same original artist, shared
     * performers, authors and arrangers, and the same spex.
     */
    int score(final Track seed, final Track track) {
        return score(seed, keys(seed), track, keys(track));
    }

    private int score(final Track seed, final Map<CreditKind, Set<String>> seedKeys, final Track track,
                      final Map<CreditKind, Set<String>> trackKeys) {
        int score = 0;

        if (shares(seedKeys, trackKeys, CreditKind.MELODY)) {
            score += 8;
        }
        if (shares(seedKeys, trackKeys, CreditKind.ORIGINAL_ARTIST)) {
            score += 4;
        }
        if (shares(seedKeys, trackKeys, CreditKind.PERFORMER)) {
            score += 3;
        }
        if (shares(seedKeys, trackKeys, CreditKind.LYRICS_AUTHOR) || shares(seedKeys, trackKeys, CreditKind.ARRANGER)) {
            score += 2;
        }
        if (sameSpex(seed.getAlbum(), track.getAlbum())) {
            score += 2;
        }
        return score;
    }

    /**
     * Whether the albums share a spex, counting revivals as their original.
     */
    private static boolean sameSpex(final Album a, final Album b) {
        return a.getSpex().stream().anyMatch(ref -> b.isAbout(ref.familyId()));
    }

    private static boolean shares(final Map<CreditKind, Set<String>> a, final Map<CreditKind, Set<String>> b, final CreditKind kind) {
        final Set<String> names = a.getOrDefault(kind, Set.of());

        return b.getOrDefault(kind, Set.of()).stream().anyMatch(names::contains);
    }

    /**
     * Who a track is credited to by kind ({@link #key(PersonDto)}). Worked out once per track, so that radio asks for a
     * number's credits once per track rather than once per pair of tracks.
     */
    private Map<CreditKind, Set<String>> keys(final Track track) {
        final Map<CreditKind, Set<String>> keys = new EnumMap<>(CreditKind.class);

        credited(track).forEach((kind, people) -> keys.put(kind, new HashSet<>(people.stream().map(BrowseService::key).toList())));
        return keys;
    }

    /**
     * Everyone credited with the kind in the listed tracks, a spexare once by the name Spexregister has for them and
     * anyone else by name, regardless of case, with how many tracks each, in Swedish order.
     */
    @Transactional(readOnly = true)
    public List<CreditDto> credits(final CreditKind kind) {
        callerService.current().requireUser();

        final Map<String, PersonDto> display = new LinkedHashMap<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();

        for (final Track track : trackRepository.findListed()) {
            for (final PersonDto person : credited(track).get(kind)) {
                display.putIfAbsent(key(person), person);
                counts.merge(key(person), 1, Integer::sum);
            }
        }

        final Collator collator = Collator.getInstance(Locale.forLanguageTag("sv"));

        return counts.entrySet().stream()
                .map(entry -> new CreditDto(Objects.requireNonNull(display.get(entry.getKey()).name()), entry.getValue(),
                        display.get(entry.getKey()).spexareId()))
                .sorted(Comparator.comparing(CreditDto::name, collator))
                .toList();
    }

    /**
     * The listed tracks credited with the kind to a spexare (spexareId), or to someone else by name regardless of case.
     * Exactly one of the two is given.
     */
    @Transactional(readOnly = true)
    public List<TrackDto> creditTracks(final CreditKind kind, final @Nullable String name, final @Nullable UUID spexareId) {
        callerService.current().requireUser();
        if ((spexareId == null) == !StringUtils.hasText(name)) {
            throw new BadRequestException("error.credit.invalid");
        }

        final String wanted = spexareId != null ? "s:" + spexareId : "n:" + key(Objects.requireNonNull(name));

        return trackRepository.findListed().stream()
                .filter(track -> credited(track).get(kind).stream().map(BrowseService::key).anyMatch(wanted::equals))
                .map(catalogService::toDto)
                .toList();
    }

    /**
     * Listed tracks to play one after another. Related tracks come first, in an order that differs every time; the rest
     * is filled up at random. From an album, tracks of other albums come first and the album's own tracks, shuffled,
     * fill up what is left, so that an album that is the only one, or nearly, still has a station.
     */
    @Transactional(readOnly = true)
    public List<TrackDto> radio(final @Nullable UUID trackId, final @Nullable UUID albumId, final int limit) {
        callerService.current().requireUser();
        if (trackId != null && albumId != null) {
            throw new BadRequestException("error.radio.oneSeed");
        }

        final int size = Math.clamp(limit, 1, MAX_RADIO);
        final List<Track> listed = trackRepository.findListed();
        final List<Track> seeds = listed.stream()
                .filter(track -> track.getUuid().equals(trackId) || track.getAlbum().getUuid().equals(albumId))
                .toList();

        if ((trackId != null || albumId != null) && seeds.isEmpty()) {
            throw new ResourceNotFoundException(
                    trackId != null ? "error.track.notFound" : "error.album.notFound", Objects.requireNonNullElse(trackId, albumId));
        }

        final Set<Long> seedIds = new HashSet<>(seeds.stream().map(Track::getId).toList());
        final List<Track> candidates = new ArrayList<>(listed.stream().filter(track -> !seedIds.contains(track.getId())).toList());
        final Map<Long, Double> rank = new LinkedHashMap<>();
        final List<Map<CreditKind, Set<String>>> seedKeys = seeds.stream().map(this::keys).toList();

        for (final Track candidate : candidates) {
            final Map<CreditKind, Set<String>> candidateKeys = seeds.isEmpty() ? Map.of() : keys(candidate);
            int score = 0;

            for (int i = 0; i < seeds.size(); i++) {
                score = Math.max(score, score(seeds.get(i), seedKeys.get(i), candidate, candidateKeys));
            }

            // A little chance keeps equally good tracks from always coming in the same order
            rank.put(candidate.getId(), score + random.nextDouble() * 1.5);
        }
        candidates.sort(Comparator.comparingDouble((Track track) -> rank.getOrDefault(track.getId(), 0.0)).reversed());

        final List<Track> result = new ArrayList<>();

        if (trackId != null) {
            result.addAll(seeds);
        }
        if (seeds.isEmpty()) {
            Collections.shuffle(candidates, random);
        }
        candidates.stream().limit(Math.max(size - result.size(), 0)).forEach(result::add);
        if (albumId != null && result.size() < size) {
            final List<Track> own = new ArrayList<>(seeds);

            Collections.shuffle(own, random);
            own.stream().limit(size - result.size()).forEach(result::add);
        }
        return result.stream().map(catalogService::toDto).toList();
    }
}
