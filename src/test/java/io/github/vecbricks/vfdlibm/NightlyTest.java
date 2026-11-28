/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.vecbricks.vfdlibm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Keeps the nightly runs, {@link Sweep} and {@link Fuzz}, working between nights: each runs on a
 * few thousand inputs and must pass, their mismatch file must be in {@code Inputs.hardCases}
 * form, and in each fault run but {@link #NOT_FOR_THE_FUZZ}'s the fuzz must catch the planted
 * fault within {@link #DRAWS} inputs a thread, stopping at its first mismatch, so the nightly
 * can fail.
 */
class NightlyTest {

  @TempDir Path dir;

  @ParameterizedTest
  @EnumSource(Nightly.Function.class)
  void sweepOfASliceMatches(Nightly.Function function) throws IOException {
    assumeTrue(Faults.planted() == null);
    Path out = dir.resolve("sweep.txt");
    // 4096 high words from 0x3ff00000: x from 1 to about 1.004, both arms' common path.
    int status = Sweep.run(new String[] {
      "--function", function.id, "--part", (0x3ff00000L >> 12) + "/" + (1L << 20),
      "--seed", "0x5eed", "--threads", "2", "--out", out.toString()});
    assertEquals(Nightly.OK, status);
    List<String> lines = Files.readAllLines(out);
    assertTrue(lines.get(0).startsWith("# sweep " + function.id), lines.get(0));
    assertEquals("# total mismatches: 0 {}", lines.get(lines.size() - 1));
  }

  @ParameterizedTest
  @EnumSource(Nightly.Function.class)
  void shortFuzzMatches(Nightly.Function function) {
    assumeTrue(Faults.planted() == null);
    int status = Fuzz.run(new String[] {
      "--function", function.id, "--seed", "0x5eed", "--seconds", "0.2", "--threads", "2",
      "--out", dir.resolve("fuzz.txt").toString()});
    assertEquals(Nightly.OK, status);
  }

  @Test
  void fuzzDrawsAreBoundedAndValidated() {
    assumeTrue(Faults.planted() == null);
    String out = dir.resolve("fuzz.txt").toString();
    // A run that ignored --draws would end itself at the 20 seconds, with nothing left running.
    long start = System.nanoTime();
    assertEquals(Nightly.OK, Fuzz.run(new String[] {
      "--function", "exp", "--seed", "0x5eed", "--seconds", "20", "--draws", "4096",
      "--threads", "2", "--out", out}));
    assertTrue(System.nanoTime() - start < 10_000_000_000L, "the run ended on its seconds");
    assertEquals(Nightly.ERROR, Fuzz.run(new String[] {
      "--function", "exp", "--seed", "0x5eed", "--seconds", "600", "--draws", "0",
      "--threads", "2", "--out", out}));
    for (String bad : new String[] {"-5", "abc"}) {
      assertEquals(Nightly.ERROR, Fuzz.run(new String[] {
        "--function", "exp", "--seed", "0x5eed", "--seconds", "600", "--draws", bad,
        "--threads", "2", "--out", out}));
    }
  }

  /**
   * Faults the fuzz cannot be asked to find within {@link #DRAWS}: {@code log1p.foldShortPath},
   * whose inputs are about one in 2^29 of a window of 2^35 doubles, which only {@code
   * Log1pTest}'s witnesses reach; and {@code hypot.highWordOrder}, which changes about 2 in 10^8
   * of the pairs of one high word with both low words random, a tenth of the fuzz's draws, so
   * about one draw in 5 * 10^8 (PROOFS.md, L21), which only {@code HypotTest}'s order pairs reach.
   */
  private static final Set<String> NOT_FOR_THE_FUZZ =
      Set.of(Log1p.FOLD_SHORT_PATH, Hypot.HIGH_WORD_ORDER);

  /**
   * Inputs each fuzz thread draws in {@link #fuzzCatchesThePlantedFault}. The streams are fixed
   * by the seed, so the fuzz finds each fault at one input index, the same at the 128, 256, 512,
   * preferred and max species of the host measured; only the time to reach it varies with the
   * machine. The test runs the function faults pom.xml lists, less {@link #NOT_FOR_THE_FUZZ}.
   * Measured on an x86 laptop, one stream per run, for the faults of exp, expm1, log, log10,
   * log1p and sinh: with the test's seed 0x5eed (first thread) the index is 4,096 for all of
   * them but four, which are 69,632 (exp.thresholdMoved), 57,344 (exp.dropKForcing), 20,480
   * (expm1.dropKForcing) and 16,384 (log.thresholdMoved); the second thread's seed 0x5eee finds
   * those four at 24,576, 159,744, 110,592 and 4,096. Atan's three faults (atan.dropLo,
   * atan.splitMoved, atan.hiOneUlpOff), measured the same way with one thread, no draw bound
   * and a stop at the first mismatch, are found at 4,096 by both seeds. So are tanh's four
   * (tanh.splitMoved, tanh.tinyMoved, tanh.thresholdMoved, tanh.twoOneUlpOff), measured the same
   * way and observed on 28 November 2026 on an x86 laptop with AVX-512 (JDK 25), at 512, 256 and
   * 128 bits alike (an AVX2 host has the last two), each seed in a run of its own, so that one
   * thread draws the stream that thread of the test would: {@code java --add-modules
   * jdk.incubator.vector -Dvfdlibm.fault=<fault> -cp target/classes:target/test-classes
   * io.github.vecbricks.vfdlibm.Fuzz --function tanh --species <512, 256 or 128> --seed 0x5eed
   * --seconds 600 --threads 1 --stop-after 1 --out <file>}, and again with {@code --seed 0x5eee},
   * printed "fuzzed 4096 inputs" for each fault; a change to {@code Fuzz.draw} or its edges moves
   * the count, which the same command then re-derives on the reader's host. Not measured: asin's
   * three faults and cosh's five, nor the faults of the functions of two arguments (atan2, hypot,
   * pow), whose draws ({@code Fuzz.drawPair}) gained the pairs of one high word for issue 173
   * while those of one argument ({@code Fuzz.draw}), measured here, did not change; CI's fault
   * runs found each of the pair functions' faults after that change but hypot.highWordOrder,
   * left out above. Over 20 seeds sinh's faults need at most 8,192 and the longest
   * is 614,400 (exp.dropKForcing), which a million would clear only 1.6 times, but the seed is
   * fixed. One thread finding the fault is enough, so a fault's index is the smaller of its two
   * threads': the largest is 57,344 (exp.dropKForcing), and a million inputs is 17 times that (14
   * times the first thread's alone, 69,632). The time was the trouble: on GitHub's x86 runner (4
   * cores, 128 bits) the one second the test used to allow drew 32,768 inputs, 16,384 a thread, one
   * block short of expm1.dropKForcing's 20,480 (run 44893905573, job 136815350908). Now the inputs
   * are bounded and the seconds only end a hung run. The test also passes {@code --stop-after 1},
   * so a fault found costs the inputs up to it and the bound is paid in full only by a fault the
   * fuzz misses, which fails.
   */
  private static final String DRAWS = "1000000";

  /**
   * The fuzz finds each planted fault of the functions within {@link #DRAWS} inputs per
   * thread, but those of {@link #NOT_FOR_THE_FUZZ}.
   */
  @Test
  @Tag("fault")
  void fuzzCatchesThePlantedFault() {
    String fault = Faults.planted();
    assumeTrue(fault != null && !fault.startsWith("selftest."), "not a function's fault");
    assumeTrue(!NOT_FOR_THE_FUZZ.contains(fault), "a fault the fuzz is not asked to find");
    String function = fault.substring(0, fault.indexOf('.'));
    FuzzOptionsTest.Run run = FuzzOptionsTest.run(
        "--function", function, "--seed", "0x5eed", "--draws", DRAWS, "--stop-after", "1",
        "--seconds", "600", "--threads", "2", "--out", dir.resolve("fuzz.txt").toString());
    assertEquals(Nightly.MISMATCH, run.status(),
        "the fuzz missed planted fault " + fault + ": " + run.out() + run.err());
    // Without --stop-after a fault that is rare runs on to the bound (DRAWS inputs, rounded up to
    // a block, from each of two threads), and one that is dense runs on to Mismatches.ENOUGH
    // differing lane checks; these two assertions fail such a run. They do not pin the stop to
    // the first block. The test passes under every function's fault, so the first block of two
    // threads stays under ENOUGH for them; a function with many more arms may need it looked at.
    assertTrue(run.fuzzed() < 2 * Long.parseLong(DRAWS),
        fault + ": " + run.fuzzed() + " inputs fuzzed, not stopped at the first mismatch");
    assertTrue(run.differing() < Nightly.Mismatches.ENOUGH,
        fault + ": " + run.differing() + " lane checks differ, not stopped at the first mismatch");
  }

  @Test
  void mismatchFileIsAHardCasesFile() throws IOException {
    Path out = dir.resolve("m.txt");
    try (Nightly.Mismatches m = new Nightly.Mismatches(out, "a header\nreplay: x", "ctx")) {
      m.add("VFdlibm.exp", -1, 2, 0x3ff0000000000000L, 0x4005bf0a8b145769L, 0x4005bf0a8b14576aL);
      m.add("VFdlibm.exp", 0x5, 0, 0x4000000000000000L, 0x401d8e64b8d4ddaeL, 0L);
    }
    List<String> lines = Files.readAllLines(out);
    assertEquals(List.of(
        "# a header",
        "# replay: x",
        "# MISMATCH ctx arm=VFdlibm.exp masked=false lane=2 x=0x3ff0000000000000"
            + " expected=0x4005bf0a8b145769 actual=0x4005bf0a8b14576a",
        "0x3ff0000000000000",
        "# MISMATCH ctx arm=VFdlibm.exp masked=true mask=0x5 lane=0 x=0x4000000000000000"
            + " expected=0x401d8e64b8d4ddae actual=0x0000000000000000",
        "0x4000000000000000",
        "# total mismatches: 2 {VFdlibm.exp unmasked=1, VFdlibm.exp masked=1}"), lines);
    for (String line : lines) {
      assertTrue(line.startsWith("#") || line.matches("0x[0-9a-f]{16}"), line);
    }
  }

  @Test
  void partsAndStripes() {
    assertArrayEquals(new long[] {0x3ff00000L, 0x40000000L}, Sweep.range("1023/4096"));
    assertArrayEquals(new long[] {0L, 1L << 32}, Sweep.range("0/1"));
    long[][] stripe = Sweep.stripe("1/4");
    assertEquals(Sweep.CHUNKS / 4, stripe.length);
    assertArrayEquals(new long[] {0x00100000L, 0x00200000L}, stripe[0]);
    assertArrayEquals(new long[] {0x00500000L, 0x00600000L}, stripe[1]);
    assertArrayEquals(new long[] {0xffd00000L, 0xffe00000L}, stripe[stripe.length - 1]);
    for (String bad : new String[] {"4/4", "1/3", "-1/4", "1", "a/4", "0/8192"}) {
      assertThrows(IllegalArgumentException.class, () -> Sweep.stripe(bad), bad);
    }
    assertThrows(IllegalArgumentException.class, () -> Sweep.range("0/" + (1L << 33)));
  }

  /** Every stripe of a set of S covers its chunks once, and the S stripes cover all of them. */
  @Test
  void stripesCoverEveryHighWordOnce() {
    boolean[] seen = new boolean[Sweep.CHUNKS];
    for (int s = 0; s < 16; s++) {
      for (long[] range : Sweep.stripe(s + "/16")) {
        int chunk = (int) (range[0] >> 20);
        assertTrue(!seen[chunk], "chunk " + chunk + " twice");
        seen[chunk] = true;
        assertEquals(1L << 20, range[1] - range[0]);
      }
    }
    for (boolean b : seen) {
      assertTrue(b);
    }
  }

  @Test
  void badOptionsAreUsageErrors() {
    assertEquals(Nightly.ERROR, Sweep.run(new String[] {"--function", "exp"}));
    assertEquals(Nightly.ERROR, Sweep.run(new String[] {"--function", "sin", "--seed", "1"}));
    assertEquals(Nightly.ERROR, Fuzz.run(new String[] {"--function", "exp", "--seed", "1"}));
    assertEquals(Nightly.ERROR, Fuzz.run(new String[] {"--fucntion", "exp"}));
  }
}
