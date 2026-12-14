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

package com.hippo.lib.image;

import androidx.annotation.NonNull;

import java.io.FilterInputStream;
import java.io.InputStream;

/**
 * InputStream wrapper that carries the exact uncompressed byte size so decoders
 * can pre-allocate an exact buffer instead of growing a ByteArrayOutputStream.
 */
public final class SizedInputStream extends FilterInputStream {

    private final long mKnownSize;

    public SizedInputStream(@NonNull InputStream in, long knownSize) {
        super(in);
        mKnownSize = knownSize;
    }

    public long getKnownSize() {
        return mKnownSize;
    }
}
