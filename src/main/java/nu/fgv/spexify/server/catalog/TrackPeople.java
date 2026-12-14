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

import nu.fgv.spexify.server.catalog.CatalogDtos.PersonDto;
import nu.fgv.spexify.server.spex.NumberCredits;
import nu.fgv.spexify.server.spexare.SpexareDirectory;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Who a track credits as performers, lyrics authors and arrangers, in that order. The performers are always the
 * track's own; so are the lyrics authors and arrangers of a track that is no recording of a Spexipedia number, while a
 * recording takes the number's from Spexipedia. A spexare is shown by the name Spexregister has for them, or for a
 * number's credits the one Spexipedia gives, which is the same; one with no name (unpublished, or Spexregister
 * unavailable) has a null name, and the web shows them to editors only.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
final class TrackPeople {

    private TrackPeople() {
    }

    static List<PersonDto> of(final Track track, final @Nullable NumberCredits numberCredits, final @Nullable SpexareDirectory directory) {
        final boolean fromNumber = track.getNumberId() != null;
        final List<TrackPerson> own = track.getPeople().stream()
                .filter(person -> !fromNumber || person.getKind() == CreditKind.PERFORMER)
                .toList();
        final List<java.util.UUID> ids = own.stream().map(TrackPerson::getSpexareId).filter(Objects::nonNull).distinct().toList();
        final Map<java.util.UUID, String> names = ids.isEmpty() || directory == null ? Map.of() : directory.names(ids);
        final Function<TrackPerson, PersonDto> toDto = person -> person.getSpexareId() == null
                ? new PersonDto(person.getKind(), person.getName(), null)
                : new PersonDto(person.getKind(), names.get(person.getSpexareId()), person.getSpexareId());
        final Map<CreditKind, List<PersonDto>> byKind = own.stream()
                .collect(Collectors.groupingBy(TrackPerson::getKind, Collectors.mapping(toDto, Collectors.toList())));

        if (fromNumber && numberCredits != null) {
            final NumberCredits.Info info = numberCredits.of(track.getNumberId());

            byKind.put(CreditKind.LYRICS_AUTHOR, numberCredits.lyricsAuthors(info).stream()
                    .map(credit -> new PersonDto(CreditKind.LYRICS_AUTHOR, credit.name(), credit.spexareId())).toList());
            byKind.put(CreditKind.ARRANGER, numberCredits.arrangers(info).stream()
                    .map(credit -> new PersonDto(CreditKind.ARRANGER, credit.name(), credit.spexareId())).toList());
        }

        final List<PersonDto> result = new ArrayList<>();

        for (final CreditKind kind : List.of(CreditKind.PERFORMER, CreditKind.LYRICS_AUTHOR, CreditKind.ARRANGER)) {
            result.addAll(byKind.getOrDefault(kind, List.of()));
        }
        return result;
    }

    /**
     * The named people of the kind, joined as a record would print them, e.g. for the player and the files' tags; null
     * when there is none.
     */
    static @Nullable String joined(final List<PersonDto> people, final CreditKind kind) {
        final String joined = people.stream()
                .filter(person -> person.kind() == kind && person.name() != null)
                .map(PersonDto::name)
                .distinct()
                .collect(Collectors.joining(", "));

        return joined.isEmpty() ? null : joined;
    }
}
