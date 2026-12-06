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

package nu.fgv.spexify.server.spex;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * A spex as Spexipedia knows it.
 *
 * @param id           its id in Spexipedia
 * @param title        its title, shared with its original and revivals
 * @param year         the year it was played
 * @param revival      whether it is a revival of an older spex
 * @param parentId     the original, for a revival
 * @param categoryId   its category, e.g. Chalmersspexet
 * @param categoryName the category's name
 * @param retired      whether Spexipedia no longer offers it for new use
 * @param posterUrl    its poster (a revival without one has its original's) as a JPEG, public
 * @param posterSvgUrl the same poster as Spexipedia keeps it when it is an SVG, public; null for any other image
 * @param premiere     the date of its premiere, yyyy-mm-dd, from its published page
 * @author Anders Jacobsson
 * @since 1.0
 */
public record SpexDto(UUID id, @Nullable String title, @Nullable Integer year, boolean revival,
                      @Nullable UUID parentId, @Nullable UUID categoryId, @Nullable String categoryName,
                      boolean retired, @Nullable String posterUrl, @Nullable String posterSvgUrl,
                      @Nullable String premiere) {

    public SpexDto(final UUID id, final @Nullable String title, final @Nullable Integer year, final boolean revival,
                   final @Nullable UUID parentId, final @Nullable UUID categoryId, final @Nullable String categoryName) {
        this(id, title, year, revival, parentId, categoryId, categoryName, false, null, null, null);
    }

    /**
     * Spexipedia's year (yyyy) as a number; null when it isn't one.
     */
    public static @Nullable Integer year(final @Nullable String year) {
        try {
            return year == null ? null : Integer.valueOf(year);
        } catch (final NumberFormatException _) {
            return null;
        }
    }
}
