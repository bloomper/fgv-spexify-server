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

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import nu.fgv.spexify.server.media.Loudness;
import nu.fgv.spexify.server.util.AbstractAuditable;
import nu.fgv.spexify.server.util.Uuids;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One song and its audio file. The file is named by the track's uuid, which is also written into its tags as
 * MusicBrainz release track id, so that edits never move the file and Navidrome's id for it stays the same.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Entity
@Table(name = "track")
@Getter
@Setter
public class Track extends AbstractAuditable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "uuid", nullable = false, updatable = false, length = 36)
    private UUID uuid = Uuids.v7();

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "album_id", nullable = false)
    private Album album;

    @Column(name = "disc_number", nullable = false)
    private int discNumber = 1;

    /**
     * The side of a record, e.g. "A", for records that have sides.
     */
    @Column(name = "side")
    private @Nullable String side;

    @Column(name = "track_number", nullable = false)
    private int trackNumber;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "melody")
    private @Nullable String melody;

    /**
     * Who the track credits as performers, lyrics authors and arrangers, in order per kind. A track that is a recording
     * of a Spexipedia number takes its lyrics authors and arrangers from the number instead and keeps only performers.
     */
    @ElementCollection
    @CollectionTable(name = "track_person", joinColumns = @JoinColumn(name = "track_id"))
    @OrderColumn(name = "position")
    private List<TrackPerson> people = new ArrayList<>();

    @Column(name = "lyrics")
    private @Nullable String lyrics;

    @Column(name = "lyrics_synced", nullable = false)
    private boolean lyricsSynced;

    /**
     * The number in Spexipedia the track is a recording of, with its title copied.
     */
    @Column(name = "number_id", length = 36)
    private @Nullable UUID numberId;

    @Column(name = "number_title")
    private @Nullable String numberTitle;

    /**
     * The number's kind in Spexipedia, e.g. an overture.
     */
    @Column(name = "number_kind_id", length = 36)
    private @Nullable UUID numberKindId;

    /**
     * Null until the track has audio: a track of the discography may wait for its file.
     */
    @Column(name = "file_extension")
    private @Nullable String fileExtension;

    @Column(name = "file_format")
    private @Nullable String fileFormat;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    /**
     * The SHA-256 of the file an import brought, before any conversion.
     */
    @Column(name = "source_checksum")
    private @org.jspecify.annotations.Nullable String sourceChecksum;

    @Column(name = "file_checksum")
    private @Nullable String fileChecksum;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    @Column(name = "bitrate")
    private @Nullable Integer bitrate;

    @Column(name = "loudness_lufs")
    private @Nullable Double loudnessLufs;

    @Column(name = "true_peak_dbfs")
    private @Nullable Double truePeakDbfs;

    @Enumerated(EnumType.STRING)
    @Column(name = "location", nullable = false)
    private Location location = Location.UNPUBLISHED;

    @Column(name = "tags_hash")
    private @Nullable String tagsHash;

    @Column(name = "published", nullable = false)
    private boolean published = true;

    @Column(name = "trashed_at")
    private @Nullable Instant trashedAt;

    @Column(name = "navidrome_id")
    private @Nullable String navidromeId;

    public boolean isTrashed() {
        return trashedAt != null;
    }

    /**
     * Whether the track has its audio file; one without it is only an entry of the discography.
     */
    public boolean hasAudio() {
        return fileExtension != null;
    }

    /**
     * Where the file belongs: the trash when the track or its album is trashed, the music folder when both are
     * published, otherwise outside Navidrome's sight.
     */
    public Location desiredLocation() {
        if (isTrashed() || album.isTrashed()) {
            return Location.TRASH;
        }
        return album.isPublished() && published ? Location.MUSIC : Location.UNPUBLISHED;
    }

    /**
     * Visible to listeners: with audio, in the music folder.
     */
    public boolean isListed() {
        return hasAudio() && desiredLocation() == Location.MUSIC;
    }

    /**
     * Shown in the discography: published and not trashed, with or without audio.
     */
    public boolean isInDiscography() {
        return published && !isTrashed() && album.isListed();
    }

    /**
     * The measured loudness, or null before it is measured.
     */
    public @Nullable Loudness loudness() {
        return loudnessLufs == null || truePeakDbfs == null ? null : new Loudness(loudnessLufs, truePeakDbfs);
    }

    public void setLoudness(final @Nullable Loudness loudness) {
        this.loudnessLufs = loudness == null ? null : loudness.integratedLufs();
        this.truePeakDbfs = loudness == null ? null : loudness.truePeakDbfs();
    }

    /**
     * The loudness of the album's listed and measured tracks together, for album gain; null when there are none.
     */
    public @Nullable Loudness albumLoudness() {
        return Loudness.album(album.getTracks().stream()
                .filter(Track::isListed)
                .filter(track -> track.loudness() != null)
                .map(track -> new Loudness.Measured(Objects.requireNonNull(track.loudness()), track.getDurationMs()))
                .toList());
    }

    public String fileName() {
        return uuid + "." + fileExtension;
    }

    /**
     * The people the track itself credits with the kind, in order.
     */
    public List<TrackPerson> peopleOf(final CreditKind kind) {
        return people.stream().filter(person -> person.getKind() == kind).toList();
    }

    /**
     * Replaces the people credited with the kind, keeping the others; the new ones come after them.
     */
    public void setPeopleOf(final CreditKind kind, final List<TrackPerson> replacement) {
        final List<TrackPerson> kept = people.stream().filter(person -> person.getKind() != kind).toList();

        people.clear();
        people.addAll(kept);
        people.addAll(replacement);
    }
}
