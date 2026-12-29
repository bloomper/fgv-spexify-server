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

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the GraphQL API returns and takes for the catalogue.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public final class CatalogDtos {

    private CatalogDtos() {
    }

    /**
     * How to order a list of albums. Ties keep the default order: newest year first, then title.
     */
    public enum AlbumSort {
        /**
         * Newest year first; the default.
         */
        YEAR_DESC,
        YEAR_ASC,
        TITLE,
        /**
         * Most recently published first.
         */
        PUBLISHED,
        /**
         * Highest weighted average rating first; unrated albums last.
         */
        RATING,
        /**
         * Most liked first.
         */
        LIKES,
        /**
         * Most played by everyone first.
         */
        PLAYS
    }

    /**
     * An album. The catalogue number, medium, dates, conductor and back cover make it an entry of the discography;
     * {@code audioTrackCount} says how many of its tracks have audio, the others being entries without it.
     */
    public record AlbumDto(UUID id, String title, @Nullable Integer year, AlbumKindService.AlbumKindDto kind,
                           @Nullable String description, List<AlbumSpexDto> spex, boolean hasCover,
                           boolean published, @Nullable Instant publishedAt, @Nullable Instant trashedAt,
                           @Nullable String navidromeId, int trackCount, double durationMs, Instant createdAt,
                           @Nullable Instant lastModifiedAt, @Nullable String catalogueNumber,
                           AlbumMediumService.@Nullable AlbumMediumDto medium, @Nullable String released,
                           @Nullable String recorded, @Nullable String conductor, boolean hasBackCover,
                           int audioTrackCount) {
    }

    public record AlbumSpexDto(UUID id, @Nullable String title, @Nullable Integer year, @Nullable Boolean revival,
                               @Nullable UUID parentId, UUID familyId, @Nullable UUID categoryId,
                               @Nullable String categoryName) {
    }

    /**
     * A track. {@code people} are who it credits as performers, lyrics authors and arrangers ({@link TrackPeople}), and
     * {@code performers}, {@code lyricsAuthor} and {@code arranger} their names joined, as a record prints them. For a
     * track that is a recording of a Spexipedia number, the melody, lyrics authors and arrangers are the number's
     * ({@code creditsFromNumber}), and {@code credits} lists all of the number's credits; they are edited in Spexipedia.
     * A track without audio ({@code hasAudio} false) is an entry of the discography only.
     */
    public record TrackDto(UUID id, UUID albumId, String albumTitle, int discNumber, int trackNumber,
                           String title, @Nullable String performers, @Nullable String melody,
                           @Nullable String lyricsAuthor, @Nullable String arranger, @Nullable String lyrics,
                           boolean lyricsSynced, @Nullable String format, double fileSize, double durationMs,
                           @Nullable Integer bitrate, boolean published, boolean listed, @Nullable Instant trashedAt,
                           @Nullable String navidromeId, boolean fileMissing, @Nullable ReplayGainDto replayGain,
                           @Nullable UUID numberId, @Nullable String numberTitle, @Nullable UUID numberKindId,
                           @Nullable String side, boolean hasAudio, boolean creditsFromNumber,
                           List<TrackCreditDto> credits, List<PersonDto> people) {
    }

    /**
     * Someone a track credits: a spexare in Spexregister, or someone outside FGV. The name is null only for a spexare
     * with no name to show (unpublished, or Spexregister unavailable), whom the web shows to editors only.
     */
    public record PersonDto(CreditKind kind, @Nullable String name, @Nullable UUID spexareId) {
    }

    /**
     * Someone to credit: a spexare when {@code spexareId} is given, otherwise someone outside FGV by name.
     */
    public record PersonInput(@Nullable UUID spexareId, @Nullable String name) {

        public static PersonInput named(final String name) {
            return new PersonInput(null, name);
        }
    }

    /**
     * One credit of the number a track is a recording of, from Spexipedia.
     */
    public record TrackCreditDto(UUID kindId, String kindNameSv, String kindNameEn, @Nullable UUID spexareId,
                                 String name) {
    }

    /**
     * ReplayGain 2.0 values: gains in dB, peaks as linear amplitudes. Album values only for listed tracks.
     */
    public record ReplayGainDto(double trackGain, double trackPeak, @Nullable Double albumGain,
                                @Nullable Double albumPeak) {
    }

    public record TrackRefDto(UUID id, String title, int discNumber, int trackNumber, UUID albumId, String albumTitle,
                              @Nullable UUID spexId) {
    }

    /**
     * A listed track that is a recording of a number, for Spexarkivet.
     */
    public record NumberTrackDto(UUID numberId, UUID trackId, String trackTitle, UUID albumId, String albumTitle) {
    }

    /**
     * Someone credited in the listed tracks with how many tracks: a spexare by id, anyone else by name.
     */
    public record CreditDto(String name, int trackCount, @Nullable UUID spexareId) {

        public CreditDto(final String name, final int trackCount) {
            this(name, trackCount, null);
        }
    }

    public record CategoryDto(UUID id, String name, int albumCount) {
    }

    public record SearchResultDto(List<AlbumDto> albums, List<TrackDto> tracks) {
    }

    public record TrashDto(List<AlbumDto> albums, List<TrackDto> tracks) {
    }

    /**
     * What to list of the albums. {@code fromYear} and {@code toYear} include their years; {@code liked} is about the
     * caller; {@code q} is part of the title, the catalogue number or a spex's title, in any case.
     */
    public record AlbumFilter(@Nullable UUID categoryId, @Nullable Integer year, @Nullable UUID spexId,
                              @Nullable Boolean includeUnpublished, @Nullable UUID kindId, @Nullable Integer fromYear,
                              @Nullable Integer toYear, @Nullable Boolean liked, @Nullable AlbumSort sort,
                              @Nullable String q) {

        public AlbumFilter(final @Nullable UUID categoryId, final @Nullable Integer year, final @Nullable UUID spexId,
                           final @Nullable Boolean includeUnpublished) {
            this(categoryId, year, spexId, includeUnpublished, null, null, null, null, null, null);
        }

        public AlbumFilter(final @Nullable UUID categoryId, final @Nullable Integer year, final @Nullable UUID spexId,
                           final @Nullable Boolean includeUnpublished, final @Nullable UUID kindId,
                           final @Nullable Integer fromYear, final @Nullable Integer toYear, final @Nullable Boolean liked,
                           final @Nullable AlbumSort sort) {
            this(categoryId, year, spexId, includeUnpublished, kindId, fromYear, toYear, liked, sort, null);
        }
    }

    public record AlbumInput(@Nullable List<UUID> spexIds, @Nullable String title, @Nullable Integer year,
                             @Nullable UUID kindId,
                             @Nullable String description, @Nullable String catalogueNumber, @Nullable UUID mediumId,
                             @Nullable String released, @Nullable String recorded, @Nullable String conductor) {

        public AlbumInput(final @Nullable List<UUID> spexIds, final @Nullable String title, final @Nullable Integer year,
                          final @Nullable UUID kindId, final @Nullable String description) {
            this(spexIds, title, year, kindId, description, null, null, null, null, null);
        }
    }

    /**
     * A track's fields. The melody, lyrics authors and arrangers are taken only for a track that is no recording of a
     * Spexipedia number; a number's are edited in Spexipedia. People not given are left as they are.
     */
    public record TrackInput(int discNumber, int trackNumber, String title, @Nullable List<PersonInput> performers,
                             @Nullable String melody, @Nullable List<PersonInput> lyricsAuthors,
                             @Nullable List<PersonInput> arrangers, @Nullable String lyrics, boolean lyricsSynced,
                             @Nullable String side) {

        public TrackInput(final int discNumber, final int trackNumber, final String title, final @Nullable List<PersonInput> performers,
                          final @Nullable String melody, final @Nullable List<PersonInput> lyricsAuthors,
                          final @Nullable List<PersonInput> arrangers, final @Nullable String lyrics, final boolean lyricsSynced) {
            this(discNumber, trackNumber, title, performers, melody, lyricsAuthors, arrangers, lyrics, lyricsSynced, null);
        }
    }
}
