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

import nu.fgv.spexify.server.util.error.BadRequestException;
import nu.fgv.spexify.server.util.image.ImageConversion;
import nu.fgv.spexify.server.util.image.SafeSvg;
import org.jspecify.annotations.Nullable;

import java.io.IOException;

/**
 * What an album's cover may be, and how it is stored. A cover is uploaded or imported as JPEG, PNG, WebP, GIF, TIFF,
 * HEIC/HEIF or SVG, read from the content. JPEG, PNG, WebP, GIF and SVG are stored as they are, TIFF as PNG and
 * HEIC/HEIF as JPEG, which browsers cannot show. An SVG must be one {@link SafeSvg} finds free of script and external
 * references, and one a browser can draw; it stays a vector for the web and Spexipedia's pages, and Navidrome, which
 * cannot read SVG, gets a PNG drawn from it ({@link #raster}) as {@code cover.png} beside the tracks.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public final class Covers {

    public static final String SVG = "svg";
    /**
     * The width an SVG cover is drawn at, as tall as its proportions make it.
     */
    static final int SVG_WIDTH = 1200;

    private Covers() {
    }

    /**
     * The cover to store.
     *
     * @throws BadRequestException {@code error.cover.invalid} for anything but the formats above or an image that cannot
     *                             be read, {@code error.cover.svg} for an SVG with script or external references
     */
    public static Cover of(final byte[] content) {
        final @Nullable String extension = MediaController.imageExtension(content);

        if (extension != null) {
            return new Cover(content, extension);
        }
        try {
            if (ImageConversion.isTiff(content)) {
                return new Cover(ImageConversion.tiffToPng(content), "png");
            }
            if (ImageConversion.isHeif(content)) {
                return new Cover(ImageConversion.heifToJpeg(content), "jpg");
            }
            if (SafeSvg.isSvg(content)) {
                if (!SafeSvg.isSafe(content)) {
                    throw new BadRequestException("error.cover.svg");
                }
                if (!SafeSvg.isDrawable(content)) {
                    throw new BadRequestException("error.cover.invalid");
                }
                return new Cover(content, SVG);
            }
        } catch (final IOException _) {
            throw new BadRequestException("error.cover.invalid");
        }
        throw new BadRequestException("error.cover.invalid");
    }

    /**
     * A stored SVG cover drawn as a PNG, for those that cannot show SVG: Navidrome and the browsers' media controls.
     */
    public static byte[] raster(final byte[] svg) throws IOException {
        return ImageConversion.svgToPng(svg, SVG_WIDTH);
    }

    /**
     * A cover ready to store, with the extension of its type: {@code jpg}, {@code png}, {@code webp}, {@code gif} or
     * {@code svg}.
     */
    public record Cover(byte[] content, String extension) {
    }
}
