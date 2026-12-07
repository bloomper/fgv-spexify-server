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

import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Publishes many albums or tracks at once, after a migration: each exactly as publishing it on its own does (its files
 * into Navidrome's music folder with their tags, the audit log), in a transaction of its own, so that what was
 * published stays published if a later one fails and the files never disagree with the database. Navidrome is asked to
 * scan once for them all, since {@link nu.fgv.spexify.server.navidrome.LibraryScanner#requestScan} only marks that a
 * scan is needed.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class BulkPublisher {

    static final int MAX_IDS = 1000;

    private final CatalogService catalogService;
    private final CallerService callerService;

    public BulkPublisher(final CatalogService catalogService, final CallerService callerService) {
        this.catalogService = catalogService;
        this.callerService = callerService;
    }

    /**
     * EDITOR. Publishes the albums given, or without ids every unpublished album outside the trash; albums already
     * published, in the trash or unknown are left as they are.
     *
     * @return how many were published
     */
    public int albums(final @Nullable List<UUID> ids) {
        callerService.current().requireEditor();
        return publish(ids == null ? catalogService.unpublishedAlbumIds() : distinct(ids), catalogService::albumPublishIfUnpublished);
    }

    /**
     * EDITOR. Publishes the tracks given, or without ids every unpublished track of a published album, neither in the
     * trash; other tracks are left as they are.
     *
     * @return how many were published
     */
    public int tracks(final @Nullable List<UUID> ids) {
        callerService.current().requireEditor();
        return publish(ids == null ? catalogService.unpublishedTrackIds() : distinct(ids),
                catalogService::trackPublishIfWaiting);
    }

    private static List<UUID> distinct(final List<UUID> ids) {
        if (ids.size() > MAX_IDS) {
            throw new BadRequestException("error.publish.tooMany", MAX_IDS);
        }
        return ids.stream().distinct().toList();
    }

    private static int publish(final List<UUID> ids, final Predicate<UUID> publishOne) {
        int published = 0;

        for (final UUID id : ids) {
            if (publishOne.test(id)) {
                published++;
            }
        }
        return published;
    }
}
