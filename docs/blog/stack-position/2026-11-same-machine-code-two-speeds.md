# The same machine code, two speeds: a vector kernel that cared where its stack frame sat

<!-- DRAFT for the owner to edit, written by Claude Code (Opus 5.5) from the committed files named in
     "How I checked" and from the discussion on vfdlibm issue 202. Notes to the editor are HTML
     comments like this one; page.py drops them. Notes marked "owner:" must be resolved before
     publishing: page.py refuses to build while one stands. Notes marked "editor:" record what was
     checked. Published on vecbricks.github.io as a page built by ../page.py (its docstring has
     the command); this file is the prose, and img/*.svg, from figures.py here, are the figures. -->

<div class="summary" markdown="1" style="border: 1px solid #d6d6d6; border-radius: 12px; padding: 4px 16px; margin-bottom: 1.5em;">

**In short.** vfdlibm's `tanh` was no faster than a plain loop of `StrictMath.tanh` on an AMD
EPYC 7763, though the same code was three times as fast on a newer CPU. The vector code had a branch that never ran. Taking it out made the EPYC 7763 about 55% faster on
ordinary data (the old time over the new, less one: 35% less time), but I cannot say that the
branch was the cause. I learned two things on the way: how fast a compiled loop runs can depend
on where its stack frame sits, and a benchmark that comes out flat proves nothing unless you know
it could have shown the effect. I do not yet know why the CPU cares. This post is what I measured, what I could take out of the JVM
and reproduce, and what is still open.

</div>

## A vector function that was not faster

vfdlibm computes `java.lang.StrictMath`'s functions on whole vectors of doubles, with every lane
bit-identical to what `StrictMath` returns. The point is speed: one instruction works on four or
eight doubles. So when I ported `tanh`, I benchmarked it against the obvious baseline, a loop
that calls `StrictMath.tanh` once per number.

On an Intel or an AMD AVX-512 CPU the answer was what I hoped for. On the AMD EPYC 7763, which
has AVX2 and 256-bit vectors, it was not:

[![The vector arm of tanh against the scalar loop before the fix: 0.95 times the scalar loop's speed on common data and 1.34 times on mixed data on the AMD EPYC 7763, 3.00 and 1.78 times on the AMD EPYC 9V45.](img/symptom.svg)](img/symptom.svg)

"Common data" is what a caller usually has: finite numbers. "Mixed data" puts an infinity or a NaN
in one lane of every sixteen. On the EPYC 7763 the vector code was *slower* than the loop on
common data (0.95×), and on the AVX-512 EPYC 9V45 the same code was three times as fast. The two
CPUs differ, but not by a factor of three in what a vector can do.

## A branch that never runs

The vector code is written in the Java Vector API, and it follows fdlibm's C operation by
operation. The C has a branch at its top for an infinity or a NaN: it returns `one/x + one` or
`one/x - one`, which also gives a NaN its payload and sign. My first port computed everything in
the vector except those lanes, which it handed to `StrictMath.tanh` one by one, in outline like
this:

```java
if (nonFinite.anyTrue()) {
  // a call to StrictMath.tanh for each such lane
}
```

On common data no lane is ever an infinity or a NaN, so that branch never runs. A branch that
never runs should cost nothing, and on every other CPU I tried it cost nothing. I had seen the
same shape days before: `hypot` had the same never-taken per-lane call and the same
AVX2 slowdown, and writing its non-finite lanes as plain vector operations (blends) fixed it.

For `tanh` the fix is the same idea: compute those lanes in the vector too, as blends, with no
call in the loop. Before I explain what I did with the NaN lanes, I owe an honest account of what
I did *not* find: why the never-taken branch was expensive at all.

## It is not what the compiler wrote

My first guess was the JIT compiler, C2. Maybe it compiled the loop differently on AVX2, boxing
vectors or spilling registers because of the extra branch. I built the JDK from source and made it
print what C2 decides for the benchmark's method. In the runs I looked at (the dumps are in issue 202, not committed here), the slow runs and the
fast runs had the *same machine code*. The compiler was not choosing differently; the same instructions ran at two
speeds.

What did change was where the compiled method's stack frame sat. I called the same compiled kernel
from deeper and deeper stack frames (a recursive helper kept in the interpreter, one frame per
step, so that each step moves the stack by a fixed amount) and timed it at each depth. The time was
not smooth: narrow bands of depths were much slower, recurring at a regular distance of stack. I
recorded those sweeps, for three JVM builds, as comments on
[vfdlibm issue 202](https://github.com/vecbricks/vfdlibm/issues/202) and not as committed results,
so please read them there as my notes and not as data this post stands on, and it quotes none of
their numbers. The hosted benchmarks run on Zulu's JDK 25.0.5.1, and the slowdown they show is in
the committed files above.

<!-- editor: these sweeps were laptop measurements of 28 and 29 November 2026, discussed with the
     logs on vfdlibm issue 202. Their raw output was not kept as a committed file, so this post
     draws no figure from them and quotes no number from them (a reviewer pointed out that the
     project's rule is that a performance claim traces to a committed file). -->

I have to be careful here, because the next fact is a strange one. When I went back to repeat the
sweep for this post, on the same laptop, the same JDK, the same kernel and the same boot, the bands
were gone. I tried more passes, other cores, a busy machine. I do not know why. The slowdown is
still there where it matters: on a fresh draw of the same hosted EPYC 7763 the old arm still ran
at 0.96 of the scalar loop's speed (the base rows of `tanh-pair-epyc7763-2026-11-30.txt`, by median: 18,380 ns for the vector arm
against 17,632 for the loop). Only my ability to *show* it on the laptop went away.

## Taking the JVM out

If the cause is the CPU and not the JVM, I should be able to reproduce a position-dependent slowdown
in a few lines of C. So I wrote one: a function that stores 24 vectors of 256 bits into an array in
its own stack frame and reloads them, each reload feeding the next store. A driver shifts the frame down with `alloca` and times the function at 512 positions, all positions
in turn, seven passes, keeping the minimum of each. The array's page offset moves 32 bytes every
second position, so the 512 positions cover 128 distinct page offsets, each four times.

[![Time against the page offset of the array for one C kernel at 128 page offsets 32 bytes apart: every position is within 0.5% of the fastest unless the 768-byte array reaches past the end of its 4 KiB page, which makes the kernel up to 17% slower.](img/frame-sweep.svg)](img/frame-sweep.svg)

Most positions run at the same speed. But when the 768-byte array starts late enough in a page
that it reaches into the next one (the sweep samples every 32 bytes: the array fits at page offset 3,312 and reaches into the
next page at 3,344), the function is slower, by up to 17%. That held in two launches of each of two variants of the program.

The CPU can say what happens in this kernel, because it counts. (These C-kernel numbers are
diagnostics of one laptop core, kept under this post's own data directory; they are not
performance claims about vfdlibm, whose results files are the hosted runs.) These numbers are from one Zen 5
core of my laptop; the EPYC 7763 that showed the problem is a Zen 3 core, and I measured nothing
on it but the benchmarks. The same kernel at a fast and at a slow position:

[![Counters at a fast and a slow position: 15% more cycles at the slow position, over ten thousand times as many loads that cross a 4 KiB page, 1.4 times as many that cross a cache line, and no change in store-to-load forwarding.](img/counters.svg)](img/counters.svg)

The slow position makes about 173 million loads that cross a page boundary where the fast one makes
a few thousand. Store-to-load forwarding, the other mechanism I suspected, did not move at all. (A 32-byte access that starts on a 32-byte boundary can never cross a 4 KiB
page, since 4096 is a multiple of 32; the slots here start 16 or 24 bytes past one,
which is why the sweep is not flat. The stack base is randomized, so each sweep file says which
alignment its launch had.) A 32-byte vector load that starts 8 bytes before the end of a page (as the slow position's
slot does here) has bytes in two pages and in two cache lines, and AMD's Zen 5 optimization guide says that operations misaligned across a 4 Kbyte
boundary "will in some cases incur additional significant penalties":

[![A diagram of a page's end: two copies of the same array of 24 slots of 32 bytes, one ending inside the page and one reaching into the next page, with one slot, bytes 4088 to 4119, crossing the boundary.](img/page-boundary.svg)](img/page-boundary.svg)

That is a candidate for the JVM's behaviour too, with the caveat that I showed it on a different
core. A compiled kernel with many live vectors
saves some of them in its stack frame, and which slot lands across a page depends on where the
frame sits. A change in how C2 aligns those slots
([JDK-8370473](https://bugs.openjdk.org/browse/JDK-8370473), fixed in JDK 26) is public and may be
related. I found no pull request backporting it to the upstream JDK 25 updates as of 30 November 2026,
and I did not check any vendor's build.

<!-- editor: JDK-8370473's fix version is checked against the public GitHub record, since the bug
     tracker blocked me (HTTP 403): openjdk/jdk#27969 (https://github.com/openjdk/jdk/pull/27969) was integrated on 2025-12-03 as commit
     804ce0a2394cb3f837441976e5ef6eb4b9cab257, which is contained in the tag jdk-26-ga and not in
     jdk-25-ga, and no pull request that backports it exists in the update repositories (searched
     on 2026-11-30). -->

But "plausible" is all it is, and I want to say what the C kernel does *not* show:

- It reaches 17%, well short of the slowdown the JIT-compiled kernels showed (issue 202 has those
  numbers).
- I could not put the same counters on a slow JIT-compiled run, because the laptop no longer
  produces one. So I have not shown that this is the JVM's mechanism.
- I do not know why Ubuntu's and Zulu's builds are slow at the benchmark's depth and others are not.

The sweep tool I used is in the repository now (`dev/stack-windows/StackWindows.java`), so that
anyone can look for the effect on their own machine. It comes with a warning that I now take
seriously: a sweep that finds nothing means nothing, unless you ran it on a kernel you already know
is affected on that host.

## The fix, and what it cost

Back to `tanh`. The port now computes the infinities and the NaNs in the vector, with no call:

```java
// An infinity is +1 or -1 by its sign: that is exactly what one/x + one gives.
DoubleVector special = ONE.blend(NEG_ONE, negative);
// A NaN is its input with the quiet bit set, by integer operations.
DoubleVector quieted = x.reinterpretAsLongs().or(QUIET_BIT).reinterpretAsDoubles();
special = special.blend(quieted, x.test(VectorOperators.IS_NAN));
result = result.blend(special, nonFinite);
```

(simplified from `Tanh.java`). The NaN line has a story. My first version let the vector unit
compute `one/x + one` for the NaN lanes too, and the results matched `StrictMath`. But IEEE 754
and the Java language leave a NaN result's payload and sign to the hardware, so "it matched" is a
fact about the CPUs I tested, not a promise. A review of the change asked whether I could do without it. I
could: for every NaN input `StrictMath.tanh` returns that input with the quiet bit set (I checked that for a set of chosen NaN patterns and 20,000 random payloads: a sample, not a proof), so the port now does exactly that, with
integer operations. What is left to trust is something about `StrictMath`, which the test checks
on every JDK it runs on, and nothing about a vector unit.

That choice has a price, and I measured it on five CPUs:

[![The change in time of the merged tanh against the code before it on five CPUs: the AMD EPYC 7763 54.6% faster on common data and 3.2% slower on mixed; the EPYC 9V45 5.4% and 15.7% faster; the Intel Xeon 8573C 3.8% slower and 10.9% faster; the Xeon 6973P-C 6.3% slower and 8.2% faster; the Arm Neoverse N2 4.1% slower and 14.1% faster.](img/fix.svg)](img/fix.svg)

On the host that showed the problem the common-data rows are 54.6% faster ("faster" here is the old
time over the new, less one, so 35% less time). By the pair's own rule, a change counts when both
the median and the best of its five rounds move by 10% or more, and three of the ten changes in
the figure do: the EPYC 7763's common rows, and the mixed rows of the EPYC 9V45 (+15.7%) and the
Arm host (+14.1%). The other seven do not reach 10% by both the median and the best round (the Xeon 8573C's mixed
row passes by the median alone, +10.9% against +8.0%), so I would not read a direction into any
one of them. What I do notice is the same sign on several CPUs: mixed data is up on all four hosts but
the EPYC 7763, and common data is down by 4% to 6% on the two Xeons and the Arm host, which fits
the head always computing the blends where the old code skipped a branch. The same pair files have
rows that cross the rule the wrong way, for the widths above the hardware's, which run in software: the 512-bit rows on the EPYC 7763 read
13% to 14% slower, and the Arm host's 256-bit rows 11% to 13% slower (its 512-bit rows 9%, just
under the rule); those two runs ended in a failed verdict. No client runs those widths on those
hosts.

The speed-up goes with removing the branch; I have not shown that the branch was the cause, or
that the new code is safe from a later change to its frame that could bring the slowdown back.
On the Arm host the vector code barely beats the plain loop at all (1.09× on common data, 1.02×
on mixed), which the files do not explain either.

The first version I measured, with the vector divide, was faster still on the EPYC 7763:

[![The EPYC 7763's change in time for the first form of the fix, 64.2% faster on common data and 1.1% faster on mixed, and for the form that shipped, 54.6% faster and 3.2% slower.](img/price.svg)](img/price.svg)

About ten points of the gain are gone in the shipped form, which changed three things at once: the
divide became constants for the infinities, and the NaN lanes became integer operations. The files
do not say which change cost them, and I expected dropping the divide to help, not to cost. I took
the ten points with the whole set, for a result that no longer depends on what a CPU does with a
NaN's payload.

## What I would do

- **Benchmark what your caller calls.** vfdlibm's benchmark for `atan2` times the package's
  internal arms, not the public method one call frame above them, so I do not know whether the public method is as fast as they are. Whether they differ on the hosts is an open question
  ([issue 205](https://github.com/vecbricks/vfdlibm/issues/205)).
- **Pin the core, and pass-interleave.** On a machine with different kinds of cores a benchmark
  moves with the core it lands on. Time every case once per pass and keep the minimum over passes,
  and repeat the launch: a burst of noise has to hit the same case in every pass to show.
- **Do not let one flat sweep convince you.** A search for an effect that finds nothing is
  evidence only if the same search finds the effect somewhere you know it exists.
- **Read the "common" rows first.** A caller with no infinities and no NaNs runs the branch you never
  see taken, and that is where a port that "works" can still be slow.
- **Keep the cause open until you can show it.** I thought it was the compiler, then the stack
  position, then page crossings. The data supports the second as a description and the third as
  a candidate; I will not call either a cause yet.

## How I checked

Everything is in
[docs/blog/stack-position](https://github.com/vecbricks/vfdlibm/tree/main/docs/blog/stack-position)
and in the repository's `bench/results/`, with each file's provenance at its top.

- `frame-position.c` and `collect.sh`: the C kernel and the script that ran it, twice each on one
  core of an AMD Ryzen AI 9 HX PRO 370 (a Zen 5 core, pinned, the machine idle), with the counters
  from `perf stat`; the outputs are `data/frame-position-sweep-*.txt` and
  `data/frame-position-counters.txt`.
- `bench/results/tanh-epyc7763-2026-11-29.txt` and `tanh-epyc9v45-2026-11-29.txt`: the old arm
  against the scalar loop (the first figure).
- `bench/results/tanh-pair-<host>-2026-11-30.txt`, five files (their base rows are also the old arm
  on a fresh draw of each host), and
  `tanh-pair-epyc7763-2026-11-29.txt`: the merged code, and the first form, each against the code
  before it (the fix and price figures).
- `dev/stack-windows/StackWindows.java`: the sweep tool, with a self-test.
- `TanhTest.strictMathQuietsEveryNaN` and `PROOFS.md`, lemma L24 (c): the check that
  `StrictMath.tanh` of a NaN is the NaN with its quiet bit set, over a set of chosen NaN patterns and 20,000 random payloads, and the lemma that says what is proven and what is only observed.
- vfdlibm [issue 202](https://github.com/vecbricks/vfdlibm/issues/202): the investigation,
  including the JVM sweeps I do not reproduce here.

The AMD quotation is from the Zen 5 Software Optimization Guide (AMD publication 58455), section
2.6.2. To see what C2 decides I built a JDK from source and added diagnostic printing, for
diagnosis only: nothing from its source was copied into vfdlibm, whose `tanh` was written from Sun's
fdlibm 5.3 C source.

<!-- editor: the AMD quotation is checked against the PDF itself (Zen 5 Software Optimization
     Guide, publication 58455 Revision 1.00, August 2024, section 2.6.2 "L1 Data Cache", the note
     under its misalignment text); I fetched the PDF through the kernel bugzilla, which hosts
     AMD's guides. -->

<!-- editor: the post does not credit Varka: that is the owner's decision. A sentence the owner may want; check it against issue 202 before using it, since it
     describes what Varka asked and planned: "Varka (vecbricks/varka), which
     uses vfdlibm, followed this investigation on issue 202: its questions there decided what I
     measured next, and it plans to sweep the effect on the hosted EPYC 7763." Pending at the
     time of writing, and not quoted in the post: whether the public atan2 is slower than its
     internal arm on the EPYC 7763 (issue 205), and the other hosts' 0.3.2 files. -->
