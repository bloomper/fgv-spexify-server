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

import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.AlbumInput;
import nu.fgv.spexify.server.catalog.CatalogDtos.CategoryDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.NumberTrackDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.SearchResultDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackInput;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrackRefDto;
import nu.fgv.spexify.server.catalog.CatalogDtos.TrashDto;
import nu.fgv.spexify.server.spex.SpexDto;
import nu.fgv.spexify.server.spex.SpexService;
import nu.fgv.spexify.server.spexflix.VideoLinkService;
import org.jspecify.annotations.Nullable;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.UUID;

/**
 * GraphQL for the catalogue. A thin adapter: {@link CatalogService} decides access.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Controller
public class CatalogGraphqlApi {

    private final CatalogService service;
    private final BrowseService browseService;
    private final SpexService spexService;
    private final VideoLinkService videoLinkService;
    private final BulkPublisher bulkPublisher;
    private final AlbumRestructuring restructuring;
    private final CollectionService collectionService;

    public CatalogGraphqlApi(final CatalogService service, final BrowseService browseService, final SpexService spexService,
                             final VideoLinkService videoLinkService, final BulkPublisher bulkPublisher,
                             final AlbumRestructuring restructuring, final CollectionService collectionService) {
        this.collectionService = collectionService;
        this.restructuring = restructuring;
        this.service = service;
        this.bulkPublisher = bulkPublisher;
        this.browseService = browseService;
        this.spexService = spexService;
        this.videoLinkService = videoLinkService;
    }

    @QueryMapping
    public List<CatalogDtos.CreditDto> credits(@Argument final CreditKind kind) {
        return browseService.credits(kind);
    }

    @QueryMapping
    public List<TrackDto> creditTracks(@Argument final CreditKind kind, @Argument final @Nullable String name,
                                       @Argument final @Nullable UUID spexareId) {
        return browseService.creditTracks(kind, name, spexareId);
    }

    @QueryMapping
    public nu.fgv.spexify.server.spexare.SpexareDirectory.@Nullable SpexareDto creditSpexare(@Argument final UUID id) {
        return service.creditSpexare(id);
    }

    @QueryMapping
    public List<nu.fgv.spexify.server.spexare.SpexareDirectory.SpexareDto> spexareSearch(@Argument final String q) {
        return service.spexareSearch(q);
    }

    @QueryMapping
    public List<TrackDto> radio(@Argument final @Nullable UUID trackId, @Argument final @Nullable UUID albumId,
                                @Argument final @Nullable Integer limit) {
        return browseService.radio(trackId, albumId, limit == null ? 50 : limit);
    }

    @QueryMapping
    public @Nullable AlbumDto album(@Argument final UUID id) {
        return service.album(id);
    }

    @QueryMapping
    public @Nullable TrackDto track(@Argument final UUID id) {
        return service.trackDto(id);
    }

    @QueryMapping
    public List<AlbumDto> recentAlbums(@Argument final @Nullable Integer limit) {
        return service.recent(limit == null ? 12 : limit);
    }

    @QueryMapping
    public List<AlbumDto> thisDayAlbums() {
        return service.thisDay();
    }

    @QueryMapping
    public List<CategoryDto> categories() {
        return service.categories();
    }

    @QueryMapping
    public List<Integer> years() {
        return service.years();
    }

    @QueryMapping
    public SearchResultDto search(@Argument final String q) {
        return service.search(q);
    }

    @QueryMapping
    public List<SpexDto> spexSearch(@Argument final String q) {
        return spexService.search(q);
    }

    @QueryMapping
    public TrashDto trash() {
        return service.trash();
    }

    @QueryMapping
    public List<TrackRefDto> spexTracks(@Argument final List<UUID> spexIds) {
        return service.spexTracks(spexIds);
    }

    @QueryMapping
    public List<NumberTrackDto> archiveTracks(@Argument final List<UUID> numberIds) {
        return service.archiveTracks(numberIds);
    }

    @QueryMapping
    public List<TrackDto> tracksByNavidromeIds(@Argument final List<String> ids) {
        return service.tracksByNavidromeIds(ids);
    }

    @QueryMapping
    public List<AlbumDto> albumsByNavidromeIds(@Argument final List<String> ids) {
        return service.albumsByNavidromeIds(ids);
    }

    @QueryMapping
    public List<TrackRefDto> tracksByIds(@Argument final List<UUID> ids) {
        return service.tracksByIds(ids);
    }

    @BatchMapping(typeName = "Album", field = "tracks")
    public Map<AlbumDto, List<TrackDto>> tracks(final List<AlbumDto> albums) {
        final Map<UUID, List<TrackDto>> tracks = service.tracksOf(albums.stream().map(AlbumDto::id).toList());
        final Map<AlbumDto, List<TrackDto>> result = new java.util.LinkedHashMap<>();

        albums.forEach(album -> result.put(album, tracks.getOrDefault(album.id(), List.of())));
        return result;
    }

    @BatchMapping(typeName = "Track", field = "videoLinks")
    public Map<TrackDto, List<VideoLinkService.VideoLinkDto>> videoLinks(final List<TrackDto> tracks) {
        final Map<UUID, List<VideoLinkService.VideoLinkDto>> links = videoLinkService.links(tracks.stream().map(TrackDto::id).toList());
        final Map<TrackDto, List<VideoLinkService.VideoLinkDto>> result = new java.util.LinkedHashMap<>();

        tracks.forEach(track -> result.put(track, links.getOrDefault(track.id(), List.of())));
        return result;
    }

    @MutationMapping
    public AlbumDto albumCreate(@Argument final AlbumInput input) {
        return service.albumCreate(input);
    }

    @MutationMapping
    public AlbumDto albumUpdate(@Argument final UUID id, @Argument final AlbumInput input) {
        return service.albumUpdate(id, input);
    }

    @MutationMapping
    public AlbumDto albumPublish(@Argument final UUID id, @Argument final boolean published) {
        return service.albumPublish(id, published);
    }

    @MutationMapping
    public int albumsPublish(@Argument final @Nullable List<UUID> ids) {
        return bulkPublisher.albums(ids);
    }

    @MutationMapping
    public AlbumDto albumTrash(@Argument final UUID id) {
        return service.albumTrash(id, true);
    }

    @MutationMapping
    public AlbumDto albumRestore(@Argument final UUID id) {
        return service.albumTrash(id, false);
    }

    @MutationMapping
    public @Nullable Void albumDelete(@Argument final UUID id) {
        service.albumDelete(id);
        return null;
    }

    @MutationMapping
    public AlbumDto albumCoverRemove(@Argument final UUID id) {
        return service.albumCoverRemove(id);
    }

    @MutationMapping
    public AlbumDto albumBackCoverRemove(@Argument final UUID id) {
        return service.albumBackCover(id, null, null);
    }

    public record AlbumMergeResultDto(AlbumDto album, int moved, int folded, int trashed) {
    }

    @MutationMapping
    public AlbumMergeResultDto albumsMerge(@Argument final UUID targetId, @Argument final List<UUID> sourceIds) {
        final AlbumRestructuring.MergeResult result = restructuring.merge(targetId, sourceIds);

        return new AlbumMergeResultDto(Objects.requireNonNull(service.album(result.albumId())), result.moved(), result.folded(), result.trashed());
    }

    @MutationMapping
    public AlbumDto albumSplit(@Argument final UUID id, @Argument final List<UUID> trackIds, @Argument final String title,
                               @Argument final @Nullable UUID kindId) {
        return Objects.requireNonNull(service.album(restructuring.split(id, trackIds, title, kindId)));
    }

    @MutationMapping
    public AlbumDto tracksReorder(@Argument final UUID albumId, @Argument final List<UUID> trackIds) {
        return service.tracksReorder(albumId, trackIds);
    }

    @MutationMapping
    public TrackDto trackCreate(@Argument final UUID albumId, @Argument final String uploadId) {
        return service.trackCreate(albumId, uploadId);
    }

    @MutationMapping
    public TrackDto trackUpdate(@Argument final UUID id, @Argument final TrackInput input) {
        return service.trackUpdate(id, input);
    }

    @MutationMapping
    public TrackDto trackAdd(@Argument final UUID albumId, @Argument final TrackInput input) {
        return service.trackAdd(albumId, input);
    }

    @MutationMapping
    public TrackDto trackReplaceAudio(@Argument final UUID id, @Argument final String uploadId) {
        return service.trackReplaceAudio(id, uploadId);
    }

    @MutationMapping
    public TrackDto trackPublish(@Argument final UUID id, @Argument final boolean published) {
        return service.trackPublish(id, published);
    }

    @MutationMapping
    public int tracksPublish(@Argument final @Nullable List<UUID> ids) {
        return bulkPublisher.tracks(ids);
    }

    @QueryMapping
    public List<TrackDto> unpublishedTracks() {
        return service.unpublishedTracks();
    }

    @MutationMapping
    public TrackDto trackTrash(@Argument final UUID id) {
        return service.trackTrash(id, true);
    }

    @MutationMapping
    public TrackDto trackRestore(@Argument final UUID id) {
        return service.trackTrash(id, false);
    }

    @MutationMapping
    public @Nullable Void trackDelete(@Argument final UUID id) {
        service.trackDelete(id);
        return null;
    }

    @MutationMapping
    public @Nullable Void trashEmpty() {
        collectionService.emptyTrash();
        service.trashEmpty();
        return null;
    }
}
