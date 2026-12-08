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

package nu.fgv.spexify.server.media;

import lombok.extern.slf4j.Slf4j;
import nu.fgv.spexify.server.catalog.Album;
import nu.fgv.spexify.server.catalog.Location;
import nu.fgv.spexify.server.catalog.Track;
import nu.fgv.spexify.server.config.SpexifyProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The media folder and its subfolders. Audio files are named by id ({@code <location>/<albumUuid>/<trackUuid>.<ext>}),
 * never by title, so edits never move them.
 *
 * <pre>
 * music/        published tracks and their covers, Navidrome's music folder (read-only there)
 * unpublished/  unpublished tracks
 * trash/        trashed tracks
 * covers/       every album's cover, by album uuid; beside an SVG one, a PNG drawn from it (&lt;uuid&gt;.svg.png),
 *               made when first needed and removed whenever the cover changes
 * uploads/      unfinished uploads
 * </pre>
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Component
public class MediaStorage {

    public static final String COVER = "cover";
    private static final List<String> SIDECARS = List.of("lrc", "txt");

    private final Path root;

    public MediaStorage(final SpexifyProperties properties) {
        this.root = properties.media().root().toAbsolutePath().normalize();
        for (final String folder : List.of(Location.MUSIC.folder(), Location.UNPUBLISHED.folder(), Location.TRASH.folder(), "covers", "uploads")) {
            try {
                Files.createDirectories(root.resolve(folder));
            } catch (final IOException e) {
                throw new UncheckedIOException("Could not create " + root.resolve(folder), e);
            }
        }
    }

    public static String extensionOf(final String fileName) {
        final int dot = fileName.lastIndexOf('.');

        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public Path root() {
        return root;
    }

    public Path folder(final Location location) {
        return root.resolve(location.folder());
    }

    public Path albumFolder(final Album album, final Location location) {
        return folder(location).resolve(album.getUuid().toString());
    }

    public Path trackFile(final Track track) {
        return trackFile(track, track.getLocation());
    }

    public Path trackFile(final Track track, final Location location) {
        return albumFolder(track.getAlbum(), location).resolve(track.fileName());
    }

    public Path lyricsFile(final Track track, final Location location, final boolean synced) {
        return albumFolder(track.getAlbum(), location).resolve(track.getUuid() + (synced ? ".lrc" : ".txt"));
    }

    public Path coverFile(final Album album) {
        return root.resolve("covers").resolve(album.getUuid() + "." + album.getCoverExtension());
    }

    private Path rasterCoverFile(final Album album) {
        return root.resolve("covers").resolve(album.getUuid() + "." + Covers.SVG + ".png");
    }

    /**
     * The album's cover as a raster image, for those that cannot show SVG (Navidrome, the browsers' media controls):
     * the cover itself, or for an SVG one a PNG drawn from it, made when first asked for. The cover must exist.
     */
    public Path rasterCover(final Album album) throws IOException {
        if (!Covers.SVG.equals(album.getCoverExtension())) {
            return coverFile(album);
        }

        final Path raster = rasterCoverFile(album);

        if (!Files.isRegularFile(raster)) {
            final Path made = root.resolve("uploads").resolve(album.getUuid() + "." + UUID.randomUUID() + ".png");

            Files.write(made, Covers.raster(Files.readAllBytes(coverFile(album))));
            Files.move(made, raster, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        return raster;
    }

    /**
     * The back of a record's sleeve, for the discography; Navidrome never sees it.
     */
    public Path backCoverFile(final Album album) {
        return backCoverFile(album, album.getBackCoverExtension());
    }

    private Path backCoverFile(final Album album, final @Nullable String extension) {
        return root.resolve("covers").resolve(album.getUuid() + "-back." + extension);
    }

    /**
     * Gives the album the back cover {@code content} with the extension it now has (or none, for {@code null}), in
     * place of the one with {@code oldExtension}. A replaced file is deleted when the transaction commits; on a
     * rollback a new file of another extension is removed.
     */
    public void replaceBackCover(final Album album, final @Nullable String oldExtension, final byte @Nullable [] content) throws IOException {
        final Path old = oldExtension == null ? null : backCoverFile(album, oldExtension);
        final Path current = content == null ? null : backCoverFile(album);

        if (current != null) {
            Files.createDirectories(current.getParent());
            Files.write(current, content);
        }
        afterCompletion(committed -> {
            if (committed && old != null && !old.equals(current)) {
                Files.deleteIfExists(old);
            }
            if (!committed && current != null && !current.equals(old)) {
                Files.deleteIfExists(current);
            }
        });
    }

    public Path uploadFile(final String uploadId) {
        return root.resolve("uploads").resolve(uploadId);
    }

    public boolean exists(final Track track) {
        if (!track.hasAudio()) {
            return false;
        }
        return Files.isRegularFile(trackFile(track));
    }

    /**
     * Moves a track's file and its lyrics from one location to another.
     */
    public void move(final Track track, final Location from, final Location to) throws IOException {
        final Path source = trackFile(track, from);
        final Path target = trackFile(track, to);

        Files.createDirectories(target.getParent());
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        for (final String sidecar : SIDECARS) {
            Files.deleteIfExists(source.resolveSibling(track.getUuid() + "." + sidecar));
        }
    }

    /**
     * Moves a track's file and its lyrics from the folder of one album to the folder of another, in the location the
     * track is in. A track without a file (an entry of the discography) has nothing to move. When the transaction rolls
     * back, the files are moved back, so that they always match the track's row.
     */
    public void moveToAlbum(final Track track, final Album from, final Album to) throws IOException {
        if (!track.hasAudio()) {
            return;
        }

        final Location location = track.getLocation();
        final Path source = albumFolder(from, location).resolve(track.fileName());
        final Path target = albumFolder(to, location).resolve(track.fileName());

        if (!Files.isRegularFile(source)) {
            log.warn("The file of track {} is missing from {}; its row moves without it", track.getUuid(), source);
            return;
        }
        Files.createDirectories(target.getParent());
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        for (final String sidecar : SIDECARS) {
            final Path lyrics = source.resolveSibling(track.getUuid() + "." + sidecar);

            if (Files.isRegularFile(lyrics)) {
                Files.move(lyrics, target.resolveSibling(track.getUuid() + "." + sidecar), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        afterCompletion(committed -> {
            if (!committed) {
                Files.createDirectories(source.getParent());
                Files.move(target, source, StandardCopyOption.REPLACE_EXISTING);
                for (final String sidecar : SIDECARS) {
                    final Path lyrics = target.resolveSibling(track.getUuid() + "." + sidecar);

                    if (Files.isRegularFile(lyrics)) {
                        Files.move(lyrics, source.resolveSibling(track.getUuid() + "." + sidecar), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        });
    }

    /**
     * Puts a new file in place for a track, replacing any earlier one.
     */
    public void store(final Path file, final Track track) throws IOException {
        final Path target = trackFile(track);

        Files.createDirectories(target.getParent());
        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Puts the file of a new track in place. Should the transaction roll back, the file goes back to its upload, whose
     * session the rollback keeps, so that nothing is left in the media folder without a track.
     */
    public void storeNew(final Path file, final Track track, final Path upload) throws IOException {
        store(file, track);
        afterCompletion(committed -> {
            if (!committed) {
                returnToUpload(track, upload);
                delete(track);
            }
        });
    }

    /**
     * Puts a new file in place for a track whose fields already describe it, replacing its earlier file {@code old}.
     * The earlier file is kept aside until the transaction completes: on a commit it is deleted, on a rollback it is put
     * back and the new file goes back to its upload, whose session the rollback keeps.
     */
    public void replace(final Path file, final Track track, final Path old, final Path upload) throws IOException {
        final Path aside = root.resolve("uploads").resolve(track.getUuid() + ".replaced");
        final boolean hadOld = Files.isRegularFile(old);

        if (hadOld) {
            Files.move(old, aside, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            store(file, track);
        } catch (final IOException | RuntimeException e) {
            if (hadOld) {
                Files.move(aside, old, StandardCopyOption.REPLACE_EXISTING);
            }
            throw e;
        }
        afterCompletion(committed -> {
            if (committed) {
                Files.deleteIfExists(aside);
            } else {
                returnToUpload(track, upload);
                if (hadOld) {
                    Files.createDirectories(old.getParent());
                    Files.move(aside, old, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        });
    }

    /**
     * Deletes a track's files once the transaction has committed, so that a rollback keeps them.
     */
    public void deleteAfterCommit(final Track track) {
        afterCompletion(committed -> {
            if (committed) {
                delete(track);
            }
        });
    }

    /**
     * Deletes an album's folders and cover once the transaction has committed, so that a rollback keeps them.
     */
    public void deleteAlbumAfterCommit(final Album album) {
        afterCompletion(committed -> {
            if (committed) {
                deleteAlbum(album);
            }
        });
    }

    /**
     * Moves the track's file, wherever it was placed, back to its upload.
     */
    private void returnToUpload(final Track track, final Path upload) throws IOException {
        for (final Location location : Location.values()) {
            final Path file = trackFile(track, location);

            if (Files.isRegularFile(file)) {
                Files.move(file, upload, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
        }
    }

    /**
     * Runs an action when the current transaction completes, told whether it committed; without a transaction at once,
     * as committed.
     */
    private static void afterCompletion(final Completion action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            run(action, true);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(final int status) {
                run(action, status == STATUS_COMMITTED);
            }
        });
    }

    private static void run(final Completion action, final boolean committed) {
        try {
            action.run(committed);
        } catch (final IOException | RuntimeException e) {
            log.warn("Could not finish with media files after the transaction {}: {}", committed ? "committed" : "rolled back", e.getMessage());
        }
    }

    public void delete(final Track track) throws IOException {
        for (final Location location : Location.values()) {
            final Path file = trackFile(track, location);

            Files.deleteIfExists(file);
            for (final String sidecar : SIDECARS) {
                Files.deleteIfExists(file.resolveSibling(track.getUuid() + "." + sidecar));
            }
        }
    }

    public void deleteAlbum(final Album album) throws IOException {
        for (final Location location : Location.values()) {
            FileSystemUtils.deleteRecursively(albumFolder(album, location));
        }
        if (album.getCoverExtension() != null) {
            Files.deleteIfExists(coverFile(album));
        }
        Files.deleteIfExists(rasterCoverFile(album));
        if (album.getBackCoverExtension() != null) {
            Files.deleteIfExists(backCoverFile(album));
        }
    }

    /**
     * Gives the album the cover {@code content} with the extension it now has (or none, for {@code null}), in place of
     * the one with {@code oldExtension}. The earlier cover is kept aside until the transaction completes: on a commit it
     * is deleted, on a rollback it is put back, the new one removed, and the copies beside the tracks made again, so
     * that the cover always matches the album's row. The PNG drawn from an SVG cover is removed either way, to be drawn
     * again from whichever cover the album then has.
     */
    public void replaceCover(final Album album, final @Nullable String oldExtension, final byte @Nullable [] content) throws IOException {
        final Path old = oldExtension == null ? null : root.resolve("covers").resolve(album.getUuid() + "." + oldExtension);
        final Path aside = root.resolve("uploads").resolve(album.getUuid() + "." + UUID.randomUUID() + ".cover");
        final boolean hadOld = old != null && Files.isRegularFile(old);

        if (hadOld) {
            Files.move(old, aside, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.deleteIfExists(rasterCoverFile(album));
        try {
            if (content != null) {
                Files.write(coverFile(album), content);
            }
        } catch (final IOException | RuntimeException e) {
            if (hadOld) {
                Files.move(aside, old, StandardCopyOption.REPLACE_EXISTING);
            }
            throw e;
        }
        afterCompletion(committed -> {
            if (committed) {
                Files.deleteIfExists(aside);
                return;
            }
            if (content != null) {
                Files.deleteIfExists(coverFile(album));
            }
            if (hadOld) {
                Files.move(aside, old, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.deleteIfExists(rasterCoverFile(album));
            // The rolled back row has the old cover again; so must the album's folders
            album.setCoverExtension(oldExtension);
            for (final Location location : Location.values()) {
                syncCover(album, location);
            }
        });
    }

    /**
     * Copies the album's cover into a folder that holds its tracks, or removes it from a folder that holds none. An SVG
     * cover is copied as the PNG drawn from it, {@code cover.png}: Navidrome reads raster images only.
     */
    public void syncCover(final Album album, final Location location) throws IOException {
        final Path folder = albumFolder(album, location);

        if (!Files.isDirectory(folder)) {
            return;
        }

        final boolean hasTracks;

        try (Stream<Path> files = Files.list(folder)) {
            hasTracks = files.anyMatch(file -> !file.getFileName().toString().startsWith(COVER + ".")
                    && !file.getFileName().toString().endsWith(".lrc") && !file.getFileName().toString().endsWith(".txt"));
        }
        try (DirectoryStream<Path> covers = Files.newDirectoryStream(folder, COVER + ".*")) {
            for (final Path cover : covers) {
                Files.delete(cover);
            }
        }
        if (!hasTracks) {
            try (Stream<Path> rest = Files.list(folder)) {
                if (rest.findAny().isEmpty()) {
                    Files.delete(folder);
                }
            }
            return;
        }
        if (album.getCoverExtension() != null && Files.isRegularFile(coverFile(album))) {
            final Path raster = rasterCover(album);

            Files.copy(raster, folder.resolve(COVER + "." + (raster.equals(coverFile(album)) ? album.getCoverExtension() : "png")),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Empties the media folders, for the sample data import. The folders themselves stay, because Navidrome's container
     * mounts {@code music/} and would otherwise keep pointing at the deleted one.
     */
    public void wipe() throws IOException {
        for (final String folder : List.of(Location.MUSIC.folder(), Location.UNPUBLISHED.folder(), Location.TRASH.folder(), "covers", "uploads")) {
            final Path path = root.resolve(folder);

            Files.createDirectories(path);
            try (Stream<Path> children = Files.list(path)) {
                for (final Path child : children.toList()) {
                    FileSystemUtils.deleteRecursively(child);
                }
            }
        }
    }

    @FunctionalInterface
    private interface Completion {
        void run(boolean committed) throws IOException;
    }
}
