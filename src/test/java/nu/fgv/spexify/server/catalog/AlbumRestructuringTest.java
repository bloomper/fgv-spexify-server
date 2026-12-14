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
import nu.fgv.spexify.server.media.LibraryPlacer;
import nu.fgv.spexify.server.media.MediaStorage;
import nu.fgv.spexify.server.navidrome.LibraryScanner;
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static nu.fgv.spexify.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Merging albums and splitting one: what moves, what is folded, what is kept and what is refused.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class AlbumRestructuringTest {

    private static final UUID NUMBER_1 = uuid(901);
    private static final UUID NUMBER_2 = uuid(902);
    private static final AlbumKind SHOW = new AlbumKind();

    @Mock
    private AlbumRepository albumRepository;
    @Mock
    private TrackRepository trackRepository;
    @Mock
    private AlbumKindService kindService;
    @Mock
    private CallerService callerService;
    @Mock
    private MediaStorage storage;
    @Mock
    private LibraryPlacer placer;
    @Mock
    private LibraryScanner scanner;
    @Mock
    private AuditService auditService;

    private AlbumRestructuring restructuring;

    @BeforeEach
    void setUp() {
        restructuring = new AlbumRestructuring(albumRepository, trackRepository, kindService, callerService, storage, placer, scanner,
                auditService, Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC));
        lenient().when(callerService.current()).thenReturn(TestCallers.editor());
    }

    private Album album(final long id, final String title) {
        final Album album = new Album();

        album.setId(id);
        album.setUuid(uuid(id));
        album.setTitle(title);
        album.setKind(SHOW);
        lenient().when(albumRepository.findByUuid(album.getUuid())).thenReturn(Optional.of(album));
        return album;
    }

    private static Track track(final long id, final Album album, final int number, final String title, final boolean audio, final UUID numberId) {
        final Track track = new Track();

        track.setId(id);
        track.setUuid(uuid(id));
        track.setAlbum(album);
        track.setTrackNumber(number);
        track.setTitle(title);
        track.setNumberId(numberId);
        track.setFileExtension(audio ? "mp3" : null);
        album.getTracks().add(track);
        return track;
    }

    @Test
    void anEntryWithoutAudioIsFoldedIntoTheRecordingOfTheSameNumber() throws IOException {
        final Album wiki = album(1, "Krösus");
        final Album audio = album(2, "Krösus 1992");
        final Track entry = track(11, wiki, 1, "Ouverture", false, NUMBER_1);
        final Track other = track(12, wiki, 2, "Finalen", false, NUMBER_2);
        final Track recording = track(21, audio, 7, "Ouvertyr", true, NUMBER_1);
        final Track extra = track(22, audio, 9, "Reprise", true, null);

        entry.setMelody("Ur Karl XII");
        entry.setPeopleOf(CreditKind.LYRICS_AUTHOR, List.of(TrackPerson.named(CreditKind.LYRICS_AUTHOR, "Pelle")));
        wiki.setCatalogueNumber("CCD 002");

        final AlbumRestructuring.MergeResult result = restructuring.merge(wiki.getUuid(), List.of(audio.getUuid()));

        assertThat(result).isEqualTo(new AlbumRestructuring.MergeResult(wiki.getUuid(), 1, 1, 1));
        // The recording took the entry's place and what it lacked; the entry is gone
        assertThat(recording.getAlbum()).isSameAs(wiki);
        assertThat(recording.getTrackNumber()).isEqualTo(1);
        assertThat(recording.getMelody()).isEqualTo("Ur Karl XII");
        assertThat(recording.peopleOf(CreditKind.LYRICS_AUTHOR)).extracting(TrackPerson::getName).containsExactly("Pelle");
        assertThat(wiki.getTracks()).containsExactly(recording, other, extra);
        // The track moved in continues after the album's own numbers
        assertThat(extra.getTrackNumber()).isEqualTo(3);
        assertThat(wiki.getCatalogueNumber()).isEqualTo("CCD 002");
        assertThat(audio.getTrashedAt()).isEqualTo(Instant.parse("2026-12-08T12:00:00Z"));
        verify(trackRepository).delete(entry);
        verify(storage).moveToAlbum(recording, audio, wiki);
        verify(storage).moveToAlbum(extra, audio, wiki);
    }

    @Test
    void tracksWithAudioOnBothSidesAreAllKeptAndTheTargetGetsWhatItLacks() throws IOException {
        final Album target = album(1, "Snorre");
        final Album source = album(2, "Snorre 1995");
        final Track mine = track(11, target, 1, "Ouvertyr", true, NUMBER_1);
        final Track theirs = track(21, source, 1, "Ouvertyr", true, NUMBER_1);

        source.setConductor("Anna");
        source.setYear(1995);
        target.setYear(null);

        final AlbumRestructuring.MergeResult result = restructuring.merge(target.getUuid(), List.of(source.getUuid()));

        assertThat(result.moved()).isEqualTo(1);
        assertThat(result.folded()).isZero();
        assertThat(target.getTracks()).containsExactly(mine, theirs);
        assertThat(theirs.getTrackNumber()).isEqualTo(2);
        assertThat(target.getConductor()).isEqualTo("Anna");
        assertThat(target.getYear()).isEqualTo(1995);
        verify(trackRepository, never()).delete(any());
    }

    @Test
    void albumsOfOtherSpexOrNoneAreMergedAndTheTargetGetsTheirSpex() throws IOException {
        final Album first = album(1, "Pärlor och Flugor 1");
        final Album second = album(2, "Pärlor och Flugor 2");
        final Album other = album(3, "Nobel");
        final SpexRef nobel = new SpexRef();

        nobel.setId(uuid(700));
        nobel.setTitle("Nobel");
        other.getSpex().add(nobel);
        track(11, first, 1, "Ett", true, null);
        track(21, second, 1, "Två", true, null);
        track(31, other, 1, "Tre", false, null);

        final AlbumRestructuring.MergeResult result = restructuring.merge(first.getUuid(), List.of(second.getUuid(), other.getUuid()));

        assertThat(result).isEqualTo(new AlbumRestructuring.MergeResult(first.getUuid(), 2, 0, 2));
        assertThat(first.getTracks()).extracting(Track::getTitle).containsExactly("Ett", "Två", "Tre");
        assertThat(first.getSpex()).extracting(SpexRef::getId, SpexRef::getTitle).containsExactly(tuple(uuid(700), "Nobel"));
    }

    @Test
    void aMergeNeedsAnotherAlbum() {
        final Album target = album(1, "Snorre");

        assertThatThrownBy(() -> restructuring.merge(target.getUuid(), List.of(target.getUuid())))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("error.album.mergeNothing");
    }

    @Test
    void splitMovesTheChosenTracksToANewUnpublishedAlbumNumberedFromOne() throws IOException {
        final Album source = album(1, "Geronimo 2018");
        final SpexRef ref = new SpexRef();
        final Track one = track(11, source, 6, "NelSong", true, NUMBER_1);
        final Track two = track(12, source, 9, "Stenbyte master", true, null);
        final Track three = track(13, source, 12, "Entreakt master", true, null);

        ref.setId(uuid(500));
        source.getSpex().add(ref);
        source.setPublished(true);
        source.setYear(2018);

        final UUID created = restructuring.split(source.getUuid(), List.of(three.getUuid(), two.getUuid()), " Geronimo – tagningar ", null);

        assertThat(created).isNotNull();
        assertThat(source.getTracks()).containsExactly(one);
        assertThat(two.getAlbum().getTitle()).isEqualTo("Geronimo – tagningar");
        assertThat(two.getAlbum()).isSameAs(three.getAlbum());
        assertThat(two.getAlbum().isPublished()).isFalse();
        assertThat(two.getAlbum().getYear()).isEqualTo(2018);
        assertThat(two.getAlbum().getSpex()).extracting(SpexRef::getId).containsExactly(uuid(500));
        assertThat(two.getTrackNumber()).isEqualTo(1);
        assertThat(three.getTrackNumber()).isEqualTo(2);
        verify(storage).moveToAlbum(two, source, two.getAlbum());
    }

    @Test
    void splitRefusesToMoveEverythingOrNothingOrAnUnknownTrack() {
        final Album source = album(1, "Geronimo 2018");
        final Track one = track(11, source, 1, "A", true, null);
        final Track two = track(12, source, 2, "B", true, null);

        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid(), two.getUuid()), "Nytt", null))
                .hasMessageContaining("error.album.splitAll");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(), "Nytt", null))
                .hasMessageContaining("error.album.splitTracks");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(uuid(99)), "Nytt", null))
                .hasMessageContaining("error.album.splitTracks");
        assertThatThrownBy(() -> restructuring.split(source.getUuid(), List.of(one.getUuid()), " ", null))
                .hasMessageContaining("error.album.splitTitle");
    }
}
