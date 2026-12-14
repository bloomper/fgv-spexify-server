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

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.UUID;

/**
 * Someone a track credits as a performer, lyrics author or arranger: a spexare in Spexregister, by id, or someone
 * outside FGV by name. Exactly one of the two is set; a spexare's name is Spexregister's and never stored.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
public class TrackPerson {

    /**
     * The kinds of credit a track holds people for; the melody and original artist are free text of their own.
     */
    public static final Set<CreditKind> KINDS = Set.of(CreditKind.PERFORMER, CreditKind.LYRICS_AUTHOR, CreditKind.ARRANGER);

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 20)
    private CreditKind kind;

    @Column(name = "spexare_id", length = 36)
    private @Nullable UUID spexareId;

    @Column(name = "name")
    private @Nullable String name;

    private TrackPerson(final CreditKind kind, final @Nullable UUID spexareId, final @Nullable String name) {
        if (!KINDS.contains(kind)) {
            throw new IllegalArgumentException("A track holds no people as " + kind);
        }
        this.kind = kind;
        this.spexareId = spexareId;
        this.name = name;
    }

    public static TrackPerson spexare(final CreditKind kind, final UUID spexareId) {
        return new TrackPerson(kind, spexareId, null);
    }

    public static TrackPerson named(final CreditKind kind, final String name) {
        return new TrackPerson(kind, null, name);
    }

    /**
     * The same person for another track: an element of a collection belongs to one owner.
     */
    public TrackPerson copy() {
        return new TrackPerson(kind, spexareId, name);
    }
}
