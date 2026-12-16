/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.vecbricks.vfdlibm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.DoubleUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * {@link IntelSinCos} against {@code Math.sin} and {@code Math.cos} by raw bits, on an x86 JDK,
 * where those are Intel's stubs (issue 220); on any other host the tests are skipped, since
 * {@code Math} is not this algorithm there. The inputs are the usual sampling (bit patterns over
 * the whole domain, magnitudes over each binade, uniform draws over [-pi, pi), [-100, 100),
 * [-1e6, 1e6) and [-1e300, 1e300)) and the edges: {@code 2^-252} and {@code 90112} with their
 * neighbours, subnormals, signed zeros, the infinities, NaNs, and the doubles around multiples of
 * pi/32, where the table entry changes. The main path's share of each sample is counted, and
 * asserted not small, so that a test cannot pass on the fallback to {@code Math} alone.
 *
 * <p>{@link #tablesEqualTheAssemblyWords} reads the committed {@code .S} files and compares their
 * words with {@link IntelSinCosTables}, independently of the extraction script.
 */
class IntelSinCosTest {
  private static final int N = 1_000_000;
  private static final double MAIN_LOW = 0x1p-252;
  private static final double MAIN_HIGH = 90112.0;

  private static void assumeIntelStubs() {
    String arch = System.getProperty("os.arch");
    assumeTrue(
        "amd64".equals(arch) || "x86_64".equals(arch),
        "Math.sin and Math.cos are Intel's stubs on x86 only; this host is " + arch);
    // HotSpot's stubs can be off (-XX:-UseLibmIntrinsic), and other JVMs have none: then Math is
    // fdlibm's, which differs from the stubs on about 3% of inputs, so look for one that differs.
    boolean differs = false;
    for (int i = 1; i <= 2000 && !differs; i++) {
      double x = i * 0.0137;
      differs = Math.sin(x) != StrictMath.sin(x) || Math.cos(x) != StrictMath.cos(x);
    }
    assumeTrue(differs, "Math.sin and Math.cos equal StrictMath's on 2000 inputs: no Intel stubs");
  }

  private static boolean inMainPath(double x) {
    double a = Math.abs(x);
    return a >= MAIN_LOW && a < MAIN_HIGH;
  }

  /** Compares each input; returns {main-path inputs, inputs where Math differs from StrictMath}. */
  private static long[] compare(
      String name, DoubleUnaryOperator actual, DoubleUnaryOperator math,
      DoubleUnaryOperator strict, double[] xs) {
    long main = 0;
    long fdlibmDiffers = 0;
    for (double x : xs) {
      double want = math.applyAsDouble(x);
      double got = actual.applyAsDouble(x);
      if (Double.doubleToRawLongBits(got) != Double.doubleToRawLongBits(want)) {
        throw new AssertionError(
            name + "(" + Oracle.hex(x) + "): got " + Oracle.hex(got) + ", Math gives "
                + Oracle.hex(want));
      }
      if (inMainPath(x)) {
        main++;
      }
      if (Double.doubleToRawLongBits(want)
          != Double.doubleToRawLongBits(strict.applyAsDouble(x))) {
        fdlibmDiffers++;
      }
    }
    return new long[] {main, fdlibmDiffers};
  }

  /** Runs sin and cos over {@code xs}; asserts at least {@code minMain} main-path inputs. */
  private static void both(String sample, double[] xs, long minMain, boolean needFdlibmDiff) {
    assumeIntelStubs();
    long[] s = compare("sin", IntelSinCos::sin, Math::sin, StrictMath::sin, xs);
    long[] c = compare("cos", IntelSinCos::cos, Math::cos, StrictMath::cos, xs);
    String line =
        String.format(
            "IntelSinCosTest %-22s total %9d  main path %9d  Math!=StrictMath sin %7d cos %7d",
            sample, xs.length, s[0], s[1], c[1]);
    System.out.println(line);
    assertTrue(s[0] >= minMain, sample + ": only " + s[0] + " main-path inputs");
    if (needFdlibmDiff) {
      // The comparison can tell Intel's results from fdlibm's: Math differs from StrictMath on
      // some of these inputs, so a reference that was fdlibm in disguise would fail above.
      assertTrue(s[1] > 0 && c[1] > 0, sample + ": Math equals StrictMath on every input");
    }
  }

  @Test
  void sampledBitPatterns() {
    // Bit patterns are mostly outside the main path; a large share is huge, tiny or non-finite.
    both("sampled bits", Inputs.sampled(220, 4 * N), 1, false);
  }

  @Test
  void magnitudesOverTheMainPathsBinades() {
    both("magnitudes 2^-260..2^20", Inputs.magnitudes(221, 2 * N, -260, 20), N / 2, true);
  }

  @Test
  void uniformRanges() {
    both("uniform [-pi, pi)", Inputs.uniform(222, N, -Math.PI, Math.PI), N, true);
    both("uniform [-100, 100)", Inputs.uniform(223, N, -100, 100), N, true);
    both("uniform [-1e6, 1e6)", Inputs.uniform(224, N, -1e6, 1e6), N / 20, true);
    both("uniform [-1e300, 1e300)", Inputs.uniform(225, N, -1e300, 1e300), 0, false);
  }

  @Test
  void edgesOfTheMainPath() {
    List<double[]> parts = new ArrayList<>();
    for (double edge : new double[] {MAIN_LOW, -MAIN_LOW, MAIN_HIGH, -MAIN_HIGH}) {
      parts.add(Inputs.around(edge, 64));
    }
    // Every high-word step of the window test, at its first and last double: the assembly tests
    // the high word's top 15 bits, 4 bits of the significand.
    List<Double> windowEdges = new ArrayList<>();
    for (long hi = 0x3020_0000L; hi <= 0x4100_0000L; hi += 0x1_0000L) {
      double first = Double.longBitsToDouble(hi << 32);
      double last = Double.longBitsToDouble((hi << 32) | 0xFFFF_FFFFL);
      for (double d : new double[] {first, last}) {
        windowEdges.add(d);
        windowEdges.add(-d);
      }
    }
    double[] we = new double[windowEdges.size()];
    for (int i = 0; i < we.length; i++) {
      we[i] = windowEdges.get(i);
    }
    parts.add(we);
    parts.add(Inputs.specials(MAIN_LOW, MAIN_HIGH));
    parts.add(Inputs.subnormals(226, 100_000));
    parts.add(Inputs.magnitudes(227, 100_000, -1022, -240));
    parts.add(new double[] {0.0, -0.0, 0.5, -0.5, 1, -1, Math.PI, -Math.PI, Math.PI / 2});
    both("edges", Inputs.concat(parts.toArray(new double[0][])), 1000, false);
  }

  @Test
  void signedZerosAndTinyResults() {
    assumeIntelStubs();
    for (double z : new double[] {0.0, -0.0}) {
      assertEquals(Double.doubleToRawLongBits(z), Double.doubleToRawLongBits(IntelSinCos.sin(z)));
      assertEquals(Double.doubleToRawLongBits(1.0), Double.doubleToRawLongBits(IntelSinCos.cos(z)));
    }
  }

  @Test
  void nearMultiplesOfPiOver32() {
    // N * pi/32 rounded, with its neighbours: the reduced argument is smallest there, and the
    // table's entry and the compensation terms matter most. N covers every table entry many times
    // and reaches the window's top (932560 is the assembly's own bound on N).
    SplittableRandom random = new SplittableRandom(228);
    double[] xs = new double[2 * 100_000 * 7];
    int k = 0;
    for (int i = 0; i < 100_000; i++) {
      long n = i < 4096 ? i : random.nextLong(1, 932_560);
      double base = n * (Math.PI / 32);
      for (int d = -3; d <= 3; d++) {
        double x = base;
        for (int j = 0; j < Math.abs(d); j++) {
          x = d < 0 ? Math.nextDown(x) : Math.nextUp(x);
        }
        xs[k++] = x;
        xs[k++] = -x;
      }
    }
    both("near N*pi/32", xs, k / 2, true);
  }

  @Test
  void everyTableEntryAtItsOwnAngle() {
    // x in [j*pi/32 - pi/64, j*pi/32 + pi/64] for each j in 0..127 (twice around), 4096 draws each.
    SplittableRandom random = new SplittableRandom(229);
    double[] xs = new double[128 * 4096];
    for (int j = 0; j < 128; j++) {
      double centre = j * (Math.PI / 32);
      for (int i = 0; i < 4096; i++) {
        xs[j * 4096 + i] = centre + (random.nextDouble() - 0.5) * (Math.PI / 32);
      }
    }
    both("per table entry", xs, xs.length - 1, true);
  }

  /** The words of each {@code .long} block after a label, as 32-bit unsigned values. */
  private static Map<String, List<Long>> labels(Path file) throws IOException {
    Map<String, List<Long>> out = new HashMap<>();
    Pattern label = Pattern.compile("^([A-Za-z_][A-Za-z_0-9]*):\\s*$");
    Pattern word = Pattern.compile("^\\s*\\.long\\s+(\\d+)\\s*$");
    String current = null;
    for (String line : Files.readAllLines(file)) {
      Matcher m = label.matcher(line);
      if (m.matches()) {
        current = m.group(1);
        out.put(current, new ArrayList<>());
        continue;
      }
      m = word.matcher(line);
      if (m.matches() && current != null) {
        out.get(current).add(Long.parseLong(m.group(1)));
      }
    }
    return out;
  }

  private static double lane(List<Long> words, int i) {
    return Double.longBitsToDouble(words.get(2 * i) | (words.get(2 * i + 1) << 32));
  }

  private static void same(double expected, double actual, String what) {
    assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual), what);
  }

  @Test
  void tablesEqualTheAssemblyWords() throws IOException {
    Path dir = Path.of("reference", "bionic-libm-x86_64");
    assertTrue(
        Files.isDirectory(dir), "run from the project's directory: no " + dir.toAbsolutePath());
    for (String file : new String[] {"s_sin.S", "s_cos.S"}) {
      Map<String, List<Long>> l = labels(dir.resolve(file));
      List<Long> table = l.get("Ctable");
      assertEquals(256 * 2, table.size(), file + " Ctable words");
      for (int i = 0; i < 256; i++) {
        same(lane(table, i), IntelSinCosTables.CTABLE[i], file + " Ctable[" + i + "]");
      }
      same(lane(l.get("SC_1"), 0), IntelSinCosTables.SC_1_LO, file + " SC_1 lo");
      same(lane(l.get("SC_1"), 1), IntelSinCosTables.SC_1_HI, file + " SC_1 hi");
      same(lane(l.get("SC_2"), 0), IntelSinCosTables.SC_2_LO, file + " SC_2 lo");
      same(lane(l.get("SC_2"), 1), IntelSinCosTables.SC_2_HI, file + " SC_2 hi");
      same(lane(l.get("SC_3"), 0), IntelSinCosTables.SC_3_LO, file + " SC_3 lo");
      same(lane(l.get("SC_3"), 1), IntelSinCosTables.SC_3_HI, file + " SC_3 hi");
      same(lane(l.get("SC_4"), 0), IntelSinCosTables.SC_4_LO, file + " SC_4 lo");
      same(lane(l.get("SC_4"), 1), IntelSinCosTables.SC_4_HI, file + " SC_4 hi");
      same(lane(l.get("P_2"), 0), IntelSinCosTables.P_2, file + " P_2");
      same(lane(l.get("P_3"), 0), IntelSinCosTables.P_3, file + " P_3");
      same(lane(l.get("PI32INV"), 0), IntelSinCosTables.PI32INV, file + " PI32INV");
      same(lane(l.get("ONEHALF"), 0), IntelSinCosTables.ONEHALF, file + " ONEHALF");
      same(lane(l.get("SIGN_MASK"), 0), -0.0, file + " SIGN_MASK");
    }
    same(lane(labels(dir.resolve("s_cos.S")).get("P_1"), 0), IntelSinCosTables.P_1, "P_1");
    same(lane(labels(dir.resolve("s_cos.S")).get("ONE"), 0), IntelSinCosTables.ONE, "ONE");
    Map<String, List<Long>> sin = labels(dir.resolve("s_sin.S"));
    same(lane(sin.get("ALL_ONES"), 0), IntelSinCosTables.ALL_ONES, "ALL_ONES");
    same(lane(sin.get("TWO_POW_55"), 0), IntelSinCosTables.TWO_POW_55, "TWO_POW_55");
    same(lane(sin.get("TWO_POW_M55"), 0), IntelSinCosTables.TWO_POW_M55, "TWO_POW_M55");
    same(lane(sin.get("P_1"), 0), IntelSinCosTables.P_1, "s_sin.S P_1 label");
    // s_sin.S loads P_1 as an immediate, not from its label.
    Matcher imm =
        Pattern.compile("movq\\s+\\$0x([0-9a-f]{16}),\\s*%r8")
            .matcher(Files.readString(dir.resolve("s_sin.S")));
    assertTrue(imm.find(), "s_sin.S's P_1 immediate");
    same(Double.longBitsToDouble(Long.parseUnsignedLong(imm.group(1), 16)),
        IntelSinCosTables.P_1, "s_sin.S P_1 immediate");
  }
}
