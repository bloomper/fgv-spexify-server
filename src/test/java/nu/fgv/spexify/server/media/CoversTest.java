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
import nu.fgv.spexify.server.util.image.ImageConversionTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Which covers are taken, and how they are stored.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class CoversTest {

    @Test
    void aCoverOfAWebFormatIsKeptAsItIs() {
        final byte[] gif = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(Covers.of(gif).content()).isEqualTo(gif);
        assertThat(Covers.of(gif).extension()).isEqualTo("gif");
    }

    @Test
    void aTiffCoverBecomesAPngAndAHeicOneAJpeg() throws IOException {
        assertThat(Covers.of(ImageConversionTest.tiff(3, 2)).extension()).isEqualTo("png");
        assertThat(Covers.of(ImageConversionTest.tiff(3, 2)).content()).startsWith(0x89, 'P', 'N', 'G');

        Assumptions.assumeTrue(ImageConversionTest.installed("heif-convert"), "heif-convert is not installed");
        assertThat(Covers.of(ImageConversionTest.heic()).extension()).isEqualTo("jpg");
        assertThat(Covers.of(ImageConversionTest.heic()).content()).startsWith(0xFF, 0xD8, 0xFF);
    }

    @Test
    void anSvgCoverIsKeptAsAVector() {
        final byte[] svg = ("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1 1\">"
                + "<rect width=\"1\" height=\"1\"/></svg>").getBytes(StandardCharsets.UTF_8);
        final Covers.Cover cover = Covers.of(svg);

        assertThat(cover.extension()).isEqualTo("svg");
        assertThat(cover.content()).isEqualTo(svg);
    }

    @Test
    void anSvgCoverIsDrawnAsAPngForWhatCannotShowSvg() throws IOException {
        Assumptions.assumeTrue(ImageConversionTest.installed("rsvg-convert"), "rsvg-convert is not installed");

        final byte[] png = Covers.raster(("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 1\">"
                + "<rect width=\"2\" height=\"1\"/></svg>").getBytes(StandardCharsets.UTF_8));

        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
        assertThat(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png)).getWidth()).isEqualTo(Covers.SVG_WIDTH);
    }

    @Test
    void anSvgCoverABrowserCannotDrawIsInvalid() {
        for (final String svg : new String[]{"<svg/>", "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect", "<svg xmlns=\"urn:other\"/>"}) {
            assertThatThrownBy(() -> Covers.of(svg.getBytes(StandardCharsets.UTF_8)))
                    .as(svg)
                    .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.cover.invalid");
        }
    }

    @Test
    void anSvgCoverWithAScriptOrAnExternalReferenceIsRefused() {
        assertThatThrownBy(() -> Covers.of("<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.cover.svg");
        assertThatThrownBy(() -> Covers.of("<svg xmlns=\"http://www.w3.org/2000/svg\"><use href=\"https://example.com/a.svg#x\"/></svg>"
                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.cover.svg");
    }

    @Test
    void anythingElseIsNotACover() {
        assertThatThrownBy(() -> Covers.of("<html></html>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("detailMessageCode", "error.cover.invalid");
    }
}
