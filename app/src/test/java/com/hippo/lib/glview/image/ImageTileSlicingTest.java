/*
 * Copyright 2026 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hippo.lib.glview.image;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.hippo.lib.image.Image;

import org.junit.Test;

import java.util.List;

public class ImageTileSlicingTest {

    @Test
    public void buildTileSpecs_preservesExactCoverageDimensionsAndAspectRatio() {
        int[][] dimensions = {
                {800, 13000},
                {1600, 13000},
                {200, 13000},
                {800, 3000},
                {1200, 900},
                {508, 2032},
                {509, 2033},
                {1, 5000},
                {800, 4096},
                {800, 4097}
        };

        for (int[] dim : dimensions) {
            int width = dim[0];
            int height = dim[1];
            List<ImageTexture.TileSpec> specs = ImageTexture.buildTileSpecs(width, height);
            assertTrue("Expected at least one tile for " + width + "x" + height, !specs.isEmpty());

            long totalArea = 0L;
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxRight = 0;
            int maxBottom = 0;

            for (int i = 0; i < specs.size(); i++) {
                ImageTexture.TileSpec spec = specs.get(i);
                assertTrue("Tile size must be 256 or 512",
                        spec.tileSize == ImageTexture.SMALL_TILE_SIZE
                                || spec.tileSize == ImageTexture.LARGE_TILE_SIZE);
                assertTrue("Tile width with borders exceeds allocated texture size",
                        spec.width > 0 && spec.width + 2 * spec.borderSize <= spec.tileSize);
                assertTrue("Tile height with borders exceeds allocated texture size",
                        spec.height > 0 && spec.height + 2 * spec.borderSize <= spec.tileSize);
                assertTrue("Tile X out of bounds", spec.offsetX >= 0 && spec.offsetX + spec.width <= width);
                assertTrue("Tile Y out of bounds", spec.offsetY >= 0 && spec.offsetY + spec.height <= height);

                totalArea += (long) spec.width * (long) spec.height;
                minX = Math.min(minX, spec.offsetX);
                minY = Math.min(minY, spec.offsetY);
                maxRight = Math.max(maxRight, spec.offsetX + spec.width);
                maxBottom = Math.max(maxBottom, spec.offsetY + spec.height);

                for (int j = i + 1; j < specs.size(); j++) {
                    ImageTexture.TileSpec other = specs.get(j);
                    boolean overlapX = spec.offsetX < other.offsetX + other.width
                            && spec.offsetX + spec.width > other.offsetX;
                    boolean overlapY = spec.offsetY < other.offsetY + other.height
                            && spec.offsetY + spec.height > other.offsetY;
                    assertTrue("Tiles must not overlap for " + width + "x" + height, !(overlapX && overlapY));
                }

                // Verify every tile with its copy borders fits within a single decoded strip
                int copyOffsetY = spec.offsetY - spec.borderSize;
                int copyHeight = spec.height + 2 * spec.borderSize;
                int stripIdx = Image.stripIndexForTile(copyOffsetY, copyHeight, height);
                int[] stripRange = Image.computeStripPixelRange(stripIdx, height, 1);
                assertNotNull(stripRange);
                int stripStartY = stripRange[2];
                int stripEndY = stripRange[3];

                int neededTop = Math.max(0, copyOffsetY);
                int neededBottom = Math.min(height, copyOffsetY + copyHeight);
                assertTrue("Tile top outside strip for " + width + "x" + height, neededTop >= stripStartY);
                assertTrue("Tile bottom outside strip for " + width + "x" + height, neededBottom <= stripEndY);
            }

            assertEquals("Origin X mismatch", 0, minX);
            assertEquals("Origin Y mismatch", 0, minY);
            assertEquals("Total tiled width mismatch", width, maxRight);
            assertEquals("Total tiled height mismatch", height, maxBottom);
            assertEquals("Exact aspect ratio mismatch",
                    (double) width / height, (double) maxRight / maxBottom, 1e-9);
            assertEquals("Exact tiled area mismatch", (long) width * (long) height, totalArea);
        }
    }

    @Test
    public void regionStripMath_alignsFourToOneWithLargeTilesAndPreservesSampledAspect() {
        assertEquals(Image.STRIP_HEIGHT, 4 * ImageTexture.LARGE_CONTENT_SIZE);

        int origW = 1600;
        int origH = 13000;
        int sampledW = Image.computeSampledDimension(origW, 2);
        int sampledH = Image.computeSampledDimension(origH, 2);
        assertEquals(800, sampledW);
        assertEquals(6500, sampledH);

        int[] strip0 = Image.computeStripPixelRange(0, origH, 2);
        assertNotNull(strip0);
        assertEquals(0, strip0[0]);
        assertEquals((2032 + 8) * 2, strip0[1]);

        int lastStrip = (sampledH - 1) / Image.STRIP_HEIGHT;
        int[] tailStrip = Image.computeStripPixelRange(lastStrip, origH, 2);
        assertNotNull(tailStrip);
        assertEquals(origH, tailStrip[1]);
    }
}
