# bionic's x86_64 `sin` and `cos`: the reference sources of issue 220

`s_sin.S` and `s_cos.S` are Intel's `sin` and `cos` for x86_64 as AOSP's bionic libm carried them
from 2014 to 2022 (`libm/x86_64/`), under Intel's BSD 3-clause licence (their notice is the
first lines of each file and is in `NOTICE`). They are the only source `IntelSinCos` may be written
from: never HotSpot's stubs (GPLv2), never OpenJDK, glibc or any other implementation. They are reference only: never assembled by the build, never in the jar, and kept
byte for byte as they were received.

## Where they come from

Varka's `sql/varka/plans/m8/VARKA-771.md` 1.1 records the provenance: Intel's engineers added the
files to bionic in commit `5d4f0e6a26b6` ("Add the optimized implementation of 18 math functions
for x86 and x86_64 respectively"), and bionic removed them on 18 November 2022 (`a0faeb299d3a`,
"Remove remaining ASCII binary blobs"). Those two hashes are quoted from Varka's record.

**Confirmed on 16 December 2026.** Both files are byte for byte `libm/x86_64/s_sin.S` and
`libm/x86_64/s_cos.S` of `https://android.googlesource.com/platform/bionic` at commit
`5d4f0e6a26b6` (31 October 2014): `git show 5d4f0e6a26b6:libm/x86_64/s_sin.S | sha256sum` and the
same for `s_cos.S` give the hashes below, in a blob-filtered clone read without a checkout. The
files' history there is `5d4f0e6a2` (added), `c68ec152d` (20 August 2020, the `.note.GNU-stack`
directives) and `a0faeb299` (18 November 2022, removed). The behaviour is checked too: the files,
assembled by Varka's 771, equal `Math.sin` and `Math.cos` on 5,242,896 inputs each, and the
transliteration in this repository equals `Math` on the inputs of `IntelSinCosTest`.

SHA-256, in `sha256sum` format, to check the copies here with `sha256sum -c` in this directory:

    ffbd626bd9ac87764214b7731451c8b6906308cc1ac0bce6fd31f32c631b1738  s_sin.S
    1ebdd577f3714a7af2366a7ec4b12fe6699bb91baa09473e1a50203d3cffb48a  s_cos.S

## What is taken from them

The algorithm (their comments describe it: the reduction `x = N*pi/32 + r`, the 64-entry table,
the four-part sum) and the operations' order, written out in Java in `IntelSinCos.java`, and the
data, extracted by script (`dev/intel-sincos-extract.py`) into the generated
`IntelSinCosTables.java`. The large-argument path (`2^16*1.375 <= |x|`, Payne-Hanek) and the NaN
and infinity path are not ported yet; `IntelSinCos` calls `Math` there.

## Intel's notice

    Copyright (c) 2014, Intel Corporation
    All rights reserved.

    Redistribution and use in source and binary forms, with or without
    modification, are permitted provided that the following conditions are met:

        * Redistributions of source code must retain the above copyright notice,
        * this list of conditions and the following disclaimer.

        * Redistributions in binary form must reproduce the above copyright notice,
        * this list of conditions and the following disclaimer in the documentation
        * and/or other materials provided with the distribution.

        * Neither the name of Intel Corporation nor the names of its contributors
        * may be used to endorse or promote products derived from this software
        * without specific prior written permission.

    THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
    ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
    WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
    DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
    ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
    (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
    LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
    ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
    (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
    SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
