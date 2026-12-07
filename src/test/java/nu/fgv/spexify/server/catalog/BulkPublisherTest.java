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
import nu.fgv.spexify.server.user.CallerService;
import nu.fgv.spexify.server.util.error.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static nu.fgv.spexify.server.util.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Publishing many albums or tracks at once: each one as on its own, and only by editors.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class BulkPublisherTest {

    @Mock
    private CatalogService catalogService;
    @Mock
    private CallerService callerService;
    @InjectMocks
    private BulkPublisher publisher;

    @BeforeEach
    void setUp() {
        when(callerService.current()).thenReturn(TestCallers.editor());
    }

    @Test
    void withoutIdsEveryUnpublishedAlbumIsPublishedAndCounted() {
        when(catalogService.unpublishedAlbumIds()).thenReturn(List.of(uuid(1), uuid(2), uuid(3)));
        when(catalogService.albumPublishIfUnpublished(any(UUID.class))).thenReturn(true, false, true);

        assertThat(publisher.albums(null)).isEqualTo(2);
        verify(catalogService, times(3)).albumPublishIfUnpublished(any(UUID.class));
    }

    @Test
    void theTracksGivenArePublishedOnceEach() {
        when(catalogService.trackPublishIfWaiting(any(UUID.class))).thenReturn(true);

        assertThat(publisher.tracks(List.of(uuid(11), uuid(12), uuid(11)))).isEqualTo(2);
        verify(catalogService).trackPublishIfWaiting(uuid(11));
        verify(catalogService).trackPublishIfWaiting(uuid(12));
        verify(catalogService, never()).unpublishedTrackIds();
    }

    @Test
    void atMostAThousandAtATime() {
        assertThatThrownBy(() -> publisher.albums(Collections.nCopies(BulkPublisher.MAX_IDS + 1, uuid(1))))
                .isInstanceOf(BadRequestException.class);
        verify(catalogService, never()).albumPublishIfUnpublished(any(UUID.class));
    }

    @Test
    void onlyEditorsPublish() {
        when(callerService.current()).thenReturn(TestCallers.listener());

        assertThatThrownBy(() -> publisher.albums(null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> publisher.tracks(List.of(uuid(11)))).isInstanceOf(AccessDeniedException.class);
        verify(catalogService, never()).unpublishedAlbumIds();
    }
}
