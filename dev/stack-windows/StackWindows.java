/*
 * Licensed to the vecbricks contributors under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy of the
 * License at http://www.apache.org/licenses/LICENSE-2.0. Software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.VectorShape;
import jdk.incubator.vector.VectorSpecies;

/**
 * Does the time of a compiled kernel depend on where its frame sits on the stack? It calls the
 * kernel, a {@link Runnable}, from stack depth 0, 1, 2, ... and reports the depths at which a call
 * took more than 1.25 times the median ({@code --threshold}); {@code -v} also prints the time at
 * every depth. Whether a kernel's speed depends on its frame's position, on which JDK builds and
 * CPUs, is vfdlibm issue 202's question; a kernel that spills nothing is the control. A shared
 * machine adds slow depths by chance, so run the sweep twice and keep the depths that are slow in
 * both launches.
 *
 * <p>No library but the JDK is used. Run it from a core of one type ({@code taskset} on a machine
 * with several), with the helper that descends kept in the interpreter so that each depth moves
 * the stack by the same amount:
 *
 * <pre>
 *   java --add-modules jdk.incubator.vector -XX:UseAVX=2 -XX:MaxVectorSize=32 \
 *     '-XX:CompileCommand=exclude,StackWindows::descend' -Xss4m \
 *     dev/stack-windows/StackWindows.java --kernel spill --bits 256 --depths 900
 * </pre>
 *
 * <p>Options:
 *
 * <ul>
 *   <li>{@code --kernel}: {@code spill} (36 constants and a chain of 36 values, so about 70
 *       vectors live in each iteration), {@code control} (a
 *       multiply and an add per lane, no spill) or the name of a class with a public no-argument
 *       constructor that implements {@code Runnable} (on the class path; it is the kernel);
 *   <li>{@code --bits}: 128, 256 or 512, for the built-in kernels;
 *   <li>{@code --depths}: the deepest depth (the stack must hold it: raise {@code -Xss});
 *   <li>{@code --reps}: calls per measurement; {@code --passes}: how many times each depth is
 *       timed, in separate passes over all depths;
 *   <li>{@code --threshold}: the ratio to the median (default 1.25);
 *   <li>{@code -v}: print every depth; {@code --self-test}: check the band logic on synthetic
 *       sweeps and exit;
 *   <li>{@code --phases}: for {@code perf stat -I 250} on one core, time the middle of the widest
 *       slow band and the depth nearest the median for three seconds each, twice, with 1.5 quiet
 *       seconds between, so that counter intervals tell the phases apart; it stops when the sweep
 *       has no band.
 * </ul>
 *
 * <p>The built-in {@code spill} kernel is not a known exposed kernel: whether any kernel shows
 * windows depends on the JDK build, the CPU and the launch, so a sweep that finds none means
 * nothing without a kernel known to be exposed on that host (issue 202). The windows it finds are
 * a property of the JDK build, the CPU and the compiled frame, so read them for one of each. The
 * tool does not check that a kernel is vector code that spills and does not box: read its code
 * (hsdis, {@code SKILLS.md}, "The assembly check") or its allocation ({@code -prof gc}) before
 * reading a flat sweep. The median is the baseline, so a kernel slow at more than half of the
 * depths reads as flat: the output also gives the minimum and the maximum. Each depth moves the
 * stack by the size of one interpreter frame of {@code descend}, a multiple of 16 bytes that is
 * the same at every depth of one launch and may differ between JDK builds, so the sweep samples
 * only the stack offsets that step reaches, modulo a line or a page; a window between them is not
 * seen, and band positions of two builds with different steps are not comparable. Run it once with
 * {@code -Xlog:gc} to see that the kernel does not allocate (that it did not box). No kernel known
 * to be exposed ships with the tool; {@code --kernel} takes any {@code Runnable} on the class path,
 * so a candidate such as an arm of vfdlibm's own ports can be swept.
 */
public final class StackWindows {
  private static final int N = 1024;
  private static final double[] X = new double[N];
  private static final double[] OUT = new double[N];
  private static volatile double sink;
  private static Runnable kernel;

  private StackWindows() {}

  /** A kernel with no spill: a multiply and an add per lane, a handful of live vectors. */
  public static final class Control implements Runnable {
    private final VectorSpecies<Double> s;

    public Control(int bits) {
      s = VectorSpecies.of(double.class, VectorShape.forBitSize(bits));
    }

    @Override
    public void run() {
      for (int i = 0; i < N; i += s.length()) {
        DoubleVector x = DoubleVector.fromArray(s, X, i);
        x.mul(x).add(x).intoArray(OUT, i);
      }
    }
  }

  /**
   * A kernel with about 70 vectors live within each iteration of its loop (36 constants and a
   * chain of 36 dependent products, all of which are used again by the final combination), so that
   * more vectors are live than the 16 vector registers of AVX2 or the 32 of AVX-512 hold and C2
   * spills some to the stack at every width. It carries no vector from one iteration to the next
   * (C2 boxes those when there are many) and uses no mask (which would box at 128 bits on x86).
   * That it spills and does not box is not checked here.
   */
  public static final class Spill implements Runnable {
    private final VectorSpecies<Double> s;

    public Spill(int bits) {
      s = VectorSpecies.of(double.class, VectorShape.forBitSize(bits));
    }

    @Override
    public void run() {
      VectorSpecies<Double> s = this.s;
      DoubleVector c0 = DoubleVector.broadcast(s, 0.5);
      DoubleVector c1 = DoubleVector.broadcast(s, 0.5078125);
      DoubleVector c2 = DoubleVector.broadcast(s, 0.515625);
      DoubleVector c3 = DoubleVector.broadcast(s, 0.5234375);
      DoubleVector c4 = DoubleVector.broadcast(s, 0.53125);
      DoubleVector c5 = DoubleVector.broadcast(s, 0.5390625);
      DoubleVector c6 = DoubleVector.broadcast(s, 0.546875);
      DoubleVector c7 = DoubleVector.broadcast(s, 0.5546875);
      DoubleVector c8 = DoubleVector.broadcast(s, 0.5625);
      DoubleVector c9 = DoubleVector.broadcast(s, 0.5703125);
      DoubleVector c10 = DoubleVector.broadcast(s, 0.578125);
      DoubleVector c11 = DoubleVector.broadcast(s, 0.5859375);
      DoubleVector c12 = DoubleVector.broadcast(s, 0.59375);
      DoubleVector c13 = DoubleVector.broadcast(s, 0.6015625);
      DoubleVector c14 = DoubleVector.broadcast(s, 0.609375);
      DoubleVector c15 = DoubleVector.broadcast(s, 0.6171875);
      DoubleVector c16 = DoubleVector.broadcast(s, 0.625);
      DoubleVector c17 = DoubleVector.broadcast(s, 0.6328125);
      DoubleVector c18 = DoubleVector.broadcast(s, 0.640625);
      DoubleVector c19 = DoubleVector.broadcast(s, 0.6484375);
      DoubleVector c20 = DoubleVector.broadcast(s, 0.65625);
      DoubleVector c21 = DoubleVector.broadcast(s, 0.6640625);
      DoubleVector c22 = DoubleVector.broadcast(s, 0.671875);
      DoubleVector c23 = DoubleVector.broadcast(s, 0.6796875);
      DoubleVector c24 = DoubleVector.broadcast(s, 0.6875);
      DoubleVector c25 = DoubleVector.broadcast(s, 0.6953125);
      DoubleVector c26 = DoubleVector.broadcast(s, 0.703125);
      DoubleVector c27 = DoubleVector.broadcast(s, 0.7109375);
      DoubleVector c28 = DoubleVector.broadcast(s, 0.71875);
      DoubleVector c29 = DoubleVector.broadcast(s, 0.7265625);
      DoubleVector c30 = DoubleVector.broadcast(s, 0.734375);
      DoubleVector c31 = DoubleVector.broadcast(s, 0.7421875);
      DoubleVector c32 = DoubleVector.broadcast(s, 0.75);
      DoubleVector c33 = DoubleVector.broadcast(s, 0.7578125);
      DoubleVector c34 = DoubleVector.broadcast(s, 0.765625);
      DoubleVector c35 = DoubleVector.broadcast(s, 0.7734375);
      for (int i = 0; i < N; i += s.length()) {
        DoubleVector x = DoubleVector.fromArray(s, X, i);
        DoubleVector p0 = x.mul(c0);
        DoubleVector p1 = p0.mul(x).add(c1);
        DoubleVector p2 = p1.mul(x).add(c2);
        DoubleVector p3 = p2.mul(x).add(c3);
        DoubleVector p4 = p3.mul(x).add(c4);
        DoubleVector p5 = p4.mul(x).add(c5);
        DoubleVector p6 = p5.mul(x).add(c6);
        DoubleVector p7 = p6.mul(x).add(c7);
        DoubleVector p8 = p7.mul(x).add(c8);
        DoubleVector p9 = p8.mul(x).add(c9);
        DoubleVector p10 = p9.mul(x).add(c10);
        DoubleVector p11 = p10.mul(x).add(c11);
        DoubleVector p12 = p11.mul(x).add(c12);
        DoubleVector p13 = p12.mul(x).add(c13);
        DoubleVector p14 = p13.mul(x).add(c14);
        DoubleVector p15 = p14.mul(x).add(c15);
        DoubleVector p16 = p15.mul(x).add(c16);
        DoubleVector p17 = p16.mul(x).add(c17);
        DoubleVector p18 = p17.mul(x).add(c18);
        DoubleVector p19 = p18.mul(x).add(c19);
        DoubleVector p20 = p19.mul(x).add(c20);
        DoubleVector p21 = p20.mul(x).add(c21);
        DoubleVector p22 = p21.mul(x).add(c22);
        DoubleVector p23 = p22.mul(x).add(c23);
        DoubleVector p24 = p23.mul(x).add(c24);
        DoubleVector p25 = p24.mul(x).add(c25);
        DoubleVector p26 = p25.mul(x).add(c26);
        DoubleVector p27 = p26.mul(x).add(c27);
        DoubleVector p28 = p27.mul(x).add(c28);
        DoubleVector p29 = p28.mul(x).add(c29);
        DoubleVector p30 = p29.mul(x).add(c30);
        DoubleVector p31 = p30.mul(x).add(c31);
        DoubleVector p32 = p31.mul(x).add(c32);
        DoubleVector p33 = p32.mul(x).add(c33);
        DoubleVector p34 = p33.mul(x).add(c34);
        DoubleVector p35 = p34.mul(x).add(c35);
        DoubleVector t = p35;
        t = t.sub(p34.mul(c34));
        t = t.sub(p33.mul(c33));
        t = t.sub(p32.mul(c32));
        t = t.sub(p31.mul(c31));
        t = t.sub(p30.mul(c30));
        t = t.sub(p29.mul(c29));
        t = t.sub(p28.mul(c28));
        t = t.sub(p27.mul(c27));
        t = t.sub(p26.mul(c26));
        t = t.sub(p25.mul(c25));
        t = t.sub(p24.mul(c24));
        t = t.sub(p23.mul(c23));
        t = t.sub(p22.mul(c22));
        t = t.sub(p21.mul(c21));
        t = t.sub(p20.mul(c20));
        t = t.sub(p19.mul(c19));
        t = t.sub(p18.mul(c18));
        t = t.sub(p17.mul(c17));
        t = t.sub(p16.mul(c16));
        t = t.sub(p15.mul(c15));
        t = t.sub(p14.mul(c14));
        t = t.sub(p13.mul(c13));
        t = t.sub(p12.mul(c12));
        t = t.sub(p11.mul(c11));
        t = t.sub(p10.mul(c10));
        t = t.sub(p9.mul(c9));
        t = t.sub(p8.mul(c8));
        t = t.sub(p7.mul(c7));
        t = t.sub(p6.mul(c6));
        t = t.sub(p5.mul(c5));
        t = t.sub(p4.mul(c4));
        t = t.sub(p3.mul(c3));
        t = t.sub(p2.mul(c2));
        t = t.sub(p1.mul(c1));
        t = t.sub(p0.mul(c0));
        t.intoArray(OUT, i);
      }
    }
  }

  static double time(int reps) {
    long t0 = System.nanoTime();
    for (int r = 0; r < reps; r++) {
      kernel.run();
    }
    long t1 = System.nanoTime();
    sink += OUT[1];
    return (double) (t1 - t0) / reps;
  }

  /** Descends {@code depth} frames, then times; kept out of the compiler by the command line. */
  static double descend(int depth, long a, long b, int reps) {
    if (depth == 0) {
      return time(reps);
    }
    double r = descend(depth - 1, a + 1, b ^ a, reps);
    return r + (a + b == Long.MIN_VALUE ? 1 : 0);
  }

  /** The bands of depths slower than {@code threshold} times the median, as [first, last]. */
  static List<int[]> bands(double[] ns, double threshold) {
    double[] sorted = ns.clone();
    java.util.Arrays.sort(sorted);
    double median = sorted[sorted.length / 2];
    List<int[]> bands = new ArrayList<>();
    for (int d = 0; d < ns.length; d++) {
      if (ns[d] > threshold * median) {
        if (!bands.isEmpty() && d - bands.get(bands.size() - 1)[1] <= 1) {
          bands.get(bands.size() - 1)[1] = d;
        } else {
          bands.add(new int[] {d, d});
        }
      }
    }
    return bands;
  }

  private static void check(boolean ok, String what) {
    if (!ok) {
      throw new AssertionError("self-test failed: " + what);
    }
    System.out.println("ok: " + what);
  }

  /** The band logic on synthetic sweeps with known windows (the tool's own check). */
  static void selfTest() {
    double[] flat = new double[200];
    java.util.Arrays.fill(flat, 100.0);
    check(bands(flat, 1.25).isEmpty(), "a flat sweep has no band");
    double[] two = flat.clone();
    for (int d = 10; d <= 12; d++) {
      two[d] = 200.0;
    }
    for (int d = 37; d <= 37; d++) {
      two[d] = 200.0;
    }
    List<int[]> b = bands(two, 1.25);
    check(b.size() == 2 && b.get(0)[0] == 10 && b.get(0)[1] == 12 && b.get(1)[0] == 37
        && b.get(1)[1] == 37, "two windows, 10-12 and 37, are found");
    double[] below = flat.clone();
    below[50] = 120.0;
    check(bands(below, 1.25).isEmpty(), "a depth 1.2 times the median is under the threshold");
    double[] adjacent = flat.clone();
    adjacent[5] = 200.0;
    adjacent[7] = 200.0;
    check(bands(adjacent, 1.25).size() == 2, "windows two depths apart stay two bands");
    double[] mostlySlow = new double[200];
    java.util.Arrays.fill(mostlySlow, 200.0);
    for (int d = 0; d < 40; d++) {
      mostlySlow[d] = 100.0;
    }
    check(bands(mostlySlow, 1.25).isEmpty(),
        "a kernel slow at more than half of the depths reads as flat (the median is the baseline)");
  }

  public static void main(String[] args) throws Exception {
    String name = "spill";
    int bits = 256;
    int depths = 600;
    int reps = 1000;
    int passes = 4;
    double threshold = 1.25;
    boolean verbose = false;
    boolean phases = false;
    for (String a : args) {
      if (a.equals("--self-test")) {
        selfTest();
        return;
      }
    }
    for (int i = 0; i < args.length; i++) {
      if (args[i].startsWith("--") && !args[i].equals("--phases") && i + 1 >= args.length) {
        throw new IllegalArgumentException("option " + args[i] + " needs a value");
      }
      switch (args[i]) {
        case "--kernel" -> name = args[++i];
        case "--bits" -> bits = Integer.parseInt(args[++i]);
        case "--depths" -> depths = Integer.parseInt(args[++i]);
        case "--reps" -> reps = Integer.parseInt(args[++i]);
        case "--passes" -> passes = Integer.parseInt(args[++i]);
        case "--threshold" -> threshold = Double.parseDouble(args[++i]);
        case "-v" -> verbose = true;
        case "--phases" -> phases = true;
        default -> throw new IllegalArgumentException("unknown option " + args[i]);
      }
    }
    boolean builtIn = name.equals("spill") || name.equals("control");
    if (passes < 2 || depths < 0 || reps < 1
        || (builtIn && bits != 128 && bits != 256 && bits != 512)) {
      throw new IllegalArgumentException("need --passes >= 2 (the minimum over passes hides the"
          + " first depths' warm-up), --depths >= 0, --reps >= 1 and, for the built-in kernels,"
          + " --bits 128, 256 or 512");
    }
    if (builtIn && bits > VectorShape.preferredShape().vectorBitSize()) {
      System.out.println("WARNING: --bits " + bits + " is wider than this host's preferred vector ("
          + VectorShape.preferredShape().vectorBitSize() + " bits): the kernel may box or run in"
          + " software, and a sweep of it says little.");
    }
    kernel = switch (name) {
      case "spill" -> new Spill(bits);
      case "control" -> new Control(bits);
      default -> (Runnable) Class.forName(name).getDeclaredConstructor().newInstance();
    };
    for (int i = 0; i < N; i++) {
      X[i] = 1.0 + (i % 17) * 0.0625;
    }
    List<String> jvmArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
    if (jvmArgs.stream().noneMatch(a -> a.contains("exclude") && a.contains("descend"))) {
      System.out.println("WARNING: descend is not kept out of the compiler: its frame shrinks"
          + " when it is compiled and the depths no longer step the stack evenly. Add"
          + " -XX:CompileCommand=exclude,StackWindows::descend");
    }
    System.out.println("jvm: " + System.getProperty("java.vm.version") + " | " + jvmArgs);
    System.out.println("kernel: " + name + (name.equals("spill") || name.equals("control")
        ? " at " + bits + " bits" : "") + ", depths 0.." + depths + ", " + reps + " calls each, "
        + passes + " passes");
    for (int i = 0; i < 40000; i++) {
      kernel.run();
    }
    // The timing loop is compiled before the sweep too, by many short calls (past C2's invocation
    // threshold, not by an on-stack replacement), so that its frame is the same at every depth: at
    // a lower tier the first depths would be timed in another frame and could look like a band.
    for (int i = 0; i < 20_000; i++) {
      time(10);
    }
    // Every depth is timed once per pass and the passes run over all the depths in turn, so that a
    // burst of noise on the machine (a browser, a build) would have to hit the same depth in every
    // pass to show: the minimum over the passes is the depth's time.
    double[] ns = new double[depths + 1];
    java.util.Arrays.fill(ns, Double.MAX_VALUE);
    int reached = 0;
    try {
      for (int pass = 0; pass < passes; pass++) {
        for (int d = 0; d <= depths; d++) {
          reached = d;
          ns[d] = Math.min(ns[d], descend(d, 1, 2, reps));
        }
      }
    } catch (StackOverflowError e) {
      System.out.println("The stack overflowed at depth " + reached + ": raise -Xss or lower"
          + " --depths.");
      System.exit(2);
    }
    if (phases) {
      // For `perf stat -I`: the middle of the widest slow band, then the depth nearest the median,
      // each run for about three seconds with a quiet second and a half between, so the counter
      // intervals tell the phases apart.
      int fast = 0;
      double[] byTime = ns.clone();
      java.util.Arrays.sort(byTime);
      double med = byTime[byTime.length / 2];
      int[] widest = null;
      for (int[] band : bands(ns, threshold)) {
        if (widest == null || band[1] - band[0] > widest[1] - widest[0]) {
          widest = band;
        }
      }
      if (widest == null) {
        System.out.println("phases: the sweep has no slow band (min "
            + (long) byTime[0] + ", median " + (long) med + ", max "
            + (long) byTime[byTime.length - 1] + " ns); nothing to compare.");
        return;
      }
      int slowest = (widest[0] + widest[1]) / 2;
      for (int d = 0; d <= depths; d++) {
        if (Math.abs(ns[d] - med) < Math.abs(ns[fast] - med)) {
          fast = d;
        }
      }
      if (Math.abs(ns[fast] - med) > 0.02 * med) {
        System.out.println("note: no depth is within 2% of the median; the fast phase is the"
            + " nearest.");
      }
      System.out.printf("phases: slow depth %d (%.0f ns), fast depth %d (%.0f ns), median %.0f%n",
          slowest, ns[slowest], fast, ns[fast], med);
      for (int round = 0; round < 2; round++) {
        for (int d : new int[] {slowest, fast}) {
          Thread.sleep(1500);
          long end = System.nanoTime() + 3_000_000_000L;
          double sink = 0;
          while (System.nanoTime() < end) {
            sink += descend(d, 1, 2, reps);
          }
          System.out.println("phase depth " + d + " done " + (sink > 0 ? "" : "?"));
        }
      }
      Thread.sleep(1500);
      return;
    }
    if (verbose) {
      for (int d = 0; d <= depths; d++) {
        System.out.printf("depth %d %.0f%n", d, ns[d]);
      }
    }
    double[] sorted = ns.clone();
    java.util.Arrays.sort(sorted);
    double median = sorted[sorted.length / 2];
    List<int[]> bands = bands(ns, threshold);
    int slow = 0;
    for (int[] band : bands) {
      slow += band[1] - band[0] + 1;
    }
    System.out.printf("min %.0f, median %.0f, max %.0f ns per call; slow depths (more than %.2f"
        + " times the median): %d of %d%n", sorted[0], median, sorted[sorted.length - 1],
        threshold, slow, depths + 1);
    StringBuilder b = new StringBuilder("bands:");
    for (int[] band : bands) {
      b.append(band[0] == band[1] ? " " + band[0] : " " + band[0] + "-" + band[1]);
    }
    System.out.println(bands.isEmpty() ? "bands: none" : b);
    if (bands.size() > 1) {
      StringBuilder sp = new StringBuilder("spacing of the band starts:");
      for (int i = 1; i < bands.size(); i++) {
        sp.append(' ').append(bands.get(i)[0] - bands.get(i - 1)[0]);
      }
      System.out.println(sp);
    }
  }
}
