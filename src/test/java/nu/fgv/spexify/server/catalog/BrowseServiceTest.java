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
import nu.fgv.spexify.server.catalog.CatalogDtos.CreditDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackDto;
import nu.fgv.spexify.server.spexare.SpexareDirectory;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static nu.fgv.spexify.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Credits and radio.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class BrowseServiceTest {

    @Mock
    private TrackRepository trackRepository;
    @Mock
    private CatalogService catalogService;
    @Mock
    private CallerService callerService;
    private BrowseService service;

    private static Track track(final int id, final String title, final UUID spex, final String performers, final String melody) {
        final Album album = new Album();
        final Track track = new Track();

        album.setUuid(uuid(1000 + id));
        if (spex != null) {
            final SpexRef ref = new SpexRef();

            ref.setId(spex);
            album.getSpex().add(ref);
        }
        track.setId((long) id);
        track.setUuid(uuid(id));
        track.setAlbum(album);
        track.setTitle(title);
        track.setPeopleOf(CreditKind.PERFORMER, BrowseService.split(performers).stream()
                .map(name -> TrackPerson.named(CreditKind.PERFORMER, name)).toList());
        track.setMelody(melody);
        return track;
    }

    @BeforeEach
    void setUp() {
        service = new BrowseService(trackRepository, catalogService, callerService, new Random(1));
        lenient().when(callerService.current()).thenReturn(TestCallers.listener());
        lenient().when(catalogService.toDto(any())).thenAnswer(invocation -> {
            final Track track = invocation.getArgument(0);
            final TrackDto dto = mock(TrackDto.class);

            lenient().when(dto.title()).thenReturn(track.getTitle());
            return dto;
        });
    }

    @Test
    void namesAreSplitOnSeparatorsAndTheOriginalArtistComesFromTheParentheses() {
        assertThat(BrowseService.split("Kungen, Drottningen; Hjälten & Skurken / kungen")).containsExactly("Kungen", "Drottningen", "Hjälten", "Skurken");
        assertThat(BrowseService.split("Skurken och hans hantlangare")).containsExactly("Skurken och hans hantlangare");
        assertThat(BrowseService.originalArtist("Dancing Queen (ABBA)")).containsExactly("ABBA");
        assertThat(BrowseService.originalArtist("Sång (från förr) (Benny & Björn)")).containsExactly("Benny", "Björn");
        assertThat(BrowseService.originalArtist("Ouvertyr")).isEmpty();
    }

    @Test
    void creditsAreCountedWithoutRegardToCaseAndSortedTheSwedishWay() {
        when(trackRepository.findListed()).thenReturn(List.of(
                track(1, "A", uuid(90), "Örjan, Kören", "Dancing Queen (ABBA)"),
                track(2, "B", uuid(90), "kören", "Waterloo (ABBA)"),
                track(3, "C", uuid(91), "Anna", null)));

        assertThat(service.credits(CreditKind.PERFORMER)).containsExactly(
                new CreditDto("Anna", 1), new CreditDto("Kören", 2), new CreditDto("Örjan", 1));
        assertThat(service.credits(CreditKind.ORIGINAL_ARTIST)).containsExactly(new CreditDto("ABBA", 2));
        assertThat(service.creditTracks(CreditKind.PERFORMER, "KÖREN", null)).extracting(TrackDto::title).containsExactly("A", "B");
    }

    @Test
    void radioFromATrackStartsWithItAndPrefersTheSameMelodyAndPerformers() {
        final Track seed = track(1, "Seed", uuid(90), "Kungen", "Dancing Queen (ABBA)");
        final Track sameMelody = track(2, "Same melody", uuid(91), "Hjälten", "Dancing Queen (ABBA)");
        final Track samePerformer = track(3, "Same performer", uuid(92), "Kungen", null);
        final Track unrelated = track(4, "Unrelated", uuid(93), "Någon", null);

        when(trackRepository.findListed()).thenReturn(List.of(unrelated, samePerformer, sameMelody, seed));

        assertThat(service.radio(uuid(1), null, 10)).extracting(TrackDto::title)
                .containsExactly("Seed", "Same melody", "Same performer", "Unrelated");
        assertThat(service.radio(uuid(1), null, 2)).hasSize(2);
    }

    @Test
    void radioFromAnAlbumPlaysOtherAlbumsFirstThenItsOwnAndRadioNeedsAtMostOneSeed() {
        final Track seed = track(1, "Seed", uuid(90), "Kungen", null);
        final Track other = track(2, "Other", uuid(91), "Kungen", null);

        when(trackRepository.findListed()).thenReturn(List.of(seed, other));

        assertThat(service.radio(null, seed.getAlbum().getUuid(), 10)).extracting(TrackDto::title).containsExactly("Other", "Seed");
        assertThat(service.radio(null, seed.getAlbum().getUuid(), 1)).extracting(TrackDto::title).containsExactly("Other");
        assertThat(service.radio(null, null, 10)).hasSize(2);
        assertThatThrownBy(() -> service.radio(uuid(1), uuid(1001), 10)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void radioFromTheOnlyAlbumPlaysItsOwnTracks() {
        final Track first = track(1, "First", uuid(90), "Kungen", null);
        final Track second = track(2, "Second", uuid(90), "Kungen", null);

        second.setAlbum(first.getAlbum());
        when(trackRepository.findListed()).thenReturn(List.of(first, second));

        assertThat(service.radio(null, first.getAlbum().getUuid(), 10)).extracting(TrackDto::title)
                .containsExactlyInAnyOrder("First", "Second");
    }

    @Test
    void aSpexareIsCountedByIdUnderTheNameSpexregisterHasAndAnUnnamedOneIsLeftOut() {
        final SpexareDirectory directory = mock(SpexareDirectory.class);
        final Track first = track(1, "A", uuid(90), "Kören", null);
        final Track second = track(2, "B", uuid(90), "Bertil Basson", null);
        final Track third = track(3, "C", uuid(91), null, null);

        first.getPeople().add(TrackPerson.spexare(CreditKind.PERFORMER, uuid(70)));
        second.getPeople().add(TrackPerson.spexare(CreditKind.PERFORMER, uuid(70)));
        third.getPeople().add(TrackPerson.spexare(CreditKind.PERFORMER, uuid(71)));
        service.setSpexareDirectory(directory);
        when(directory.names(any())).thenAnswer(invocation -> {
            final java.util.Collection<UUID> ids = invocation.getArgument(0);

            return ids.contains(uuid(70)) ? Map.of(uuid(70), "Bertil ”Basen” Basson") : Map.of();
        });
        when(trackRepository.findListed()).thenReturn(List.of(first, second, third));

        // The name typed for someone else stays apart from the spexare it may be written like
        assertThat(service.credits(CreditKind.PERFORMER)).containsExactly(
                new CreditDto("Bertil Basson", 1), new CreditDto("Bertil ”Basen” Basson", 2, uuid(70)), new CreditDto("Kören", 1));
        assertThat(service.creditTracks(CreditKind.PERFORMER, null, uuid(70))).extracting(TrackDto::title).containsExactly("A", "B");
        assertThat(service.creditTracks(CreditKind.PERFORMER, "bertil basson", null)).extracting(TrackDto::title).containsExactly("B");
        assertThat(service.creditTracks(CreditKind.PERFORMER, null, uuid(71))).isEmpty();
        assertThatThrownBy(() -> service.creditTracks(CreditKind.PERFORMER, "Kören", uuid(70))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void radioCountsTheSameSpexareAsSharedPerformers() {
        final Track seed = track(1, "Seed", uuid(90), null, null);
        final Track same = track(2, "Same spexare", uuid(91), null, null);
        final Track other = track(3, "Other", uuid(92), "Någon", null);

        seed.getPeople().add(TrackPerson.spexare(CreditKind.PERFORMER, uuid(70)));
        same.getPeople().add(TrackPerson.spexare(CreditKind.PERFORMER, uuid(70)));
        when(trackRepository.findListed()).thenReturn(List.of(other, same, seed));
        service.setSpexareDirectory(mock(SpexareDirectory.class, invocation -> Map.of(uuid(70), "Bertil")));

        assertThat(service.radio(uuid(1), null, 10)).extracting(TrackDto::title).containsExactly("Seed", "Same spexare", "Other");
    }
}
