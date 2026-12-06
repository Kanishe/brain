package brain;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Read-only health check of a machine and its vault. Never writes anything. */
public final class Doctor {
  private Doctor() {}

  public enum Status { OK, WARN, FAIL, SKIP }

  public record Finding(Status status, String check, String message) {}

  public record Context(Path home, Path vault, Instant now, Host host) {}

  static final Set<String> NON_AREA_DIRS = Set.of("agent", "templates", "tasks");
  static final int MAX_LISTED = 10;
  static final Duration STALE_AFTER = Duration.ofHours(24);
  static final String SYNC_LABEL = "com.brain.sync";
  private static final DateTimeFormatter SYNC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ");
  private static final Pattern CONFLICT =
      Pattern.compile(".*(\\.sync-conflict-|\\.conflict\\d*(\\.|$)).*", Pattern.CASE_INSENSITIVE);

  public static List<Finding> run(Context c) throws IOException {
    List<Finding> out = new ArrayList<>();
    if (!checkVault(c, out)) {
      return out; // nothing else makes sense without a vault
    }
    checkManifests(c, out);
    checkConflicts(c, out);
    checkSyncStatus(c, out);
    checkAdapters(c, out);
    checkHostTools(c, out);
    return out;
  }

  public static boolean hasFailures(List<Finding> findings) {
    return findings.stream().anyMatch(f -> f.status() == Status.FAIL);
  }

  public static String format(List<Finding> findings) {
    StringBuilder sb = new StringBuilder();
    for (Finding f : findings) {
      sb.append(String.format("%-4s %s: %s\n", f.status(), f.check(), f.message()));
    }
    sb.append(String.format("%d ok, %d warnings, %d failures, %d skipped\n",
        count(findings, Status.OK), count(findings, Status.WARN),
        count(findings, Status.FAIL), count(findings, Status.SKIP)));
    return sb.toString();
  }

  private static long count(List<Finding> findings, Status s) {
    return findings.stream().filter(f -> f.status() == s).count();
  }

  private static Finding finding(Status s, String check, String message) {
    return new Finding(s, check, message);
  }

  /** Returns false when the vault itself is unusable and the other checks are pointless. */
  private static boolean checkVault(Context c, List<Finding> out) {
    if (!Files.isDirectory(c.vault())) {
      out.add(finding(Status.FAIL, "vault",
          "not found: " + c.vault() + " (use --vault or BRAIN_VAULT)"));
      return false;
    }
    Path rules = Machine.canonical(c.vault());
    try {
      if (!Files.isRegularFile(rules) || Files.size(rules) == 0) {
        out.add(finding(Status.FAIL, "vault",
            "shared rules missing or empty: " + rules + " (vault not synced yet?)"));
        return true;
      }
    } catch (IOException e) {
      out.add(finding(Status.FAIL, "vault", "cannot read " + rules + ": " + e));
      return true;
    }
    out.add(finding(Status.OK, "vault", c.vault().toString()));
    return true;
  }

  private static void checkManifests(Context c, List<Finding> out) throws IOException {
    List<Path> areas;
    try (Stream<Path> s = Files.list(c.vault())) {
      areas = s.filter(Files::isDirectory)
          .filter(p -> !p.getFileName().toString().startsWith("."))
          .filter(p -> !NON_AREA_DIRS.contains(p.getFileName().toString()))
          .sorted()
          .collect(Collectors.toList());
    }
    if (areas.isEmpty()) {
      out.add(finding(Status.WARN, "manifests", "no areas found (brain init <dir> --area NAME)"));
      return;
    }
    int problems = 0;
    for (Path dir : areas) {
      String name = dir.getFileName().toString();
      Path manifest = dir.resolve(".brain.yml");
      if (!Files.isRegularFile(manifest)) {
        out.add(finding(Status.WARN, "manifests",
            "area " + name + " has no .brain.yml (brain init " + dir + " --area " + name + ")"));
        problems++;
        continue;
      }
      try {
        for (String e : Schema.validateManifest(Yamls.load(Files.readString(manifest)))) {
          out.add(finding(Status.FAIL, "manifests", name + "/.brain.yml: " + e));
          problems++;
        }
      } catch (IOException | RuntimeException e) {
        out.add(finding(Status.FAIL, "manifests", name + "/.brain.yml: unreadable (" + e.getClass().getSimpleName() + ")"));
        problems++;
      }
    }
    if (problems == 0) {
      out.add(finding(Status.OK, "manifests", areas.size() + " areas, manifests valid"));
    }
  }

  private static void checkConflicts(Context c, List<Finding> out) throws IOException {
    // A symlinked vault root (~/brain -> elsewhere) must be walked, not visited as one file.
    Path vault = c.vault().toRealPath();
    Path agentDir = vault.resolve("agent");
    List<Path> found = new ArrayList<>();
    // No FOLLOW_LINKS: a symlink loop cannot hang the walk. Hidden directories (.obsidian,
    // .claude) are machine state and are skipped.
    Files.walkFileTree(vault, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
            boolean hidden = !dir.equals(vault) && dir.getFileName().toString().startsWith(".");
            return hidden ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
            String n = f.getFileName().toString();
            if (a.isRegularFile() && CONFLICT.matcher(n).matches() && !n.startsWith("MOC.conflict")) {
              found.add(f);
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(Path f, IOException e) {
            return FileVisitResult.CONTINUE;
          }
        });
    List<Path> rules = found.stream().filter(p -> p.startsWith(agentDir)).sorted().toList();
    List<Path> notes = found.stream().filter(p -> !p.startsWith(agentDir)).sorted().toList();
    for (Path p : rules) {
      out.add(finding(Status.FAIL, "conflicts",
          "shared rules edited on two machines, merge by hand: " + vault.relativize(p)));
    }
    if (!notes.isEmpty()) {
      String listed = notes.stream().limit(MAX_LISTED).map(p -> vault.relativize(p).toString())
          .collect(Collectors.joining(", "));
      String more = notes.size() > MAX_LISTED ? " and " + (notes.size() - MAX_LISTED) + " more" : "";
      out.add(finding(Status.WARN, "conflicts", notes.size() + " conflict file(s): " + listed + more));
    }
    if (found.isEmpty()) {
      out.add(finding(Status.OK, "conflicts", "no conflict files"));
    }
  }

  private static void checkSyncStatus(Context c, List<Finding> out) {
    Path f = c.vault().resolve(".sync-status");
    if (!Files.isRegularFile(f)) {
      out.add(finding(Status.WARN, "sync",
          "no .sync-status: sync is not set up on this machine (see sync/README.md)"));
      return;
    }
    String line;
    try {
      line = Files.readString(f).strip();
    } catch (IOException e) {
      out.add(finding(Status.WARN, "sync", "unreadable .sync-status"));
      return;
    }
    String[] parts = line.split("\\s+");
    OffsetDateTime when;
    try {
      if (parts.length != 2) {
        throw new DateTimeParseException("shape", line, 0);
      }
      when = OffsetDateTime.parse(parts[0], SYNC_TIME);
    } catch (DateTimeParseException e) {
      String shown = line.length() > 60 ? line.substring(0, 60) + "..." : line;
      out.add(finding(Status.WARN, "sync", "unreadable .sync-status: \"" + shown + "\""));
      return;
    }
    if (!parts[1].equals("ok")) {
      out.add(finding(Status.FAIL, "sync", "last sync did not finish ok: " + line));
      return;
    }
    Duration age = Duration.between(when.toInstant(), c.now());
    if (age.isNegative()) {
      age = Duration.ZERO; // clock skew: do not alarm
    }
    if (age.compareTo(STALE_AFTER) > 0) {
      out.add(finding(Status.WARN, "sync", "last successful sync " + age.toHours()
          + " h ago (older than 24 h: data from other machines may be stale)"));
    } else {
      out.add(finding(Status.OK, "sync", "last successful sync " + age.toMinutes() + " min ago"));
    }
  }

  private static void checkAdapters(Context c, List<Finding> out) throws IOException {
    Path canonical = Machine.canonical(c.vault());
    if (!Files.isRegularFile(canonical)) {
      out.add(finding(Status.SKIP, "adapters", "no shared rules file, nothing to compare"));
      return;
    }
    for (Machine.Client cl : Machine.clients(c.home())) {
      String check = "adapter " + cl.name();
      if (!Files.exists(cl.marker())) {
        out.add(finding(Status.SKIP, check, "not installed (no " + cl.marker() + ")"));
        continue;
      }
      try {
        out.add(cl.kind() == Machine.Kind.SYMLINK
            ? checkLinkAdapter(cl, check, canonical)
            : checkImportAdapter(cl, check, c.vault()));
      } catch (IOException | RuntimeException e) {
        // one unreadable adapter must not wipe out the rest of the report
        out.add(finding(Status.FAIL, check, cl.adapter() + " cannot be read (" + e.getClass().getSimpleName() + ")"));
      }
    }
  }

  private static Finding checkLinkAdapter(Machine.Client cl, String check, Path canonical)
      throws IOException {
    Path a = cl.adapter();
    boolean link = Files.isSymbolicLink(a);
    if (link && !Files.exists(a)) {
      return finding(Status.FAIL, check, a + " is a dangling symlink -> " + Files.readSymbolicLink(a));
    }
    if (!Files.exists(a)) {
      return finding(Status.WARN, check, a + " is missing (brain connect " + cl.name() + ")");
    }
    if (Files.isSameFile(a, canonical)) {
      return finding(Status.OK, check, a + (link ? " -> " : " is the same file as ") + canonical);
    }
    if (link) {
      return finding(Status.FAIL, check,
          a + " points to " + Files.readSymbolicLink(a) + ", expected " + canonical);
    }
    if (Files.mismatch(a, canonical) == -1L) {
      return finding(Status.WARN, check, a + " is a copy: it will not follow edits to "
          + canonical + " (replace it with a symlink)");
    }
    return finding(Status.FAIL, check, a + " differs from " + canonical
        + " (diff " + a + " " + canonical + ")");
  }

  private static Finding checkImportAdapter(Machine.Client cl, String check, Path vault)
      throws IOException {
    Path a = cl.adapter();
    if (Files.isSymbolicLink(a) && !Files.exists(a)) {
      return finding(Status.FAIL, check, a + " is a dangling symlink -> " + Files.readSymbolicLink(a));
    }
    if (!Files.isRegularFile(a)) {
      return finding(Status.WARN, check, a + " is missing (brain connect " + cl.name() + ")");
    }
    String want = Machine.importLine(vault);
    boolean has = Files.readAllLines(a).stream().anyMatch(l -> l.strip().equals(want));
    return has
        ? finding(Status.OK, check, a + " imports " + Machine.canonical(vault))
        : finding(Status.FAIL, check, a + " has no line " + want);
  }

  private static void checkHostTools(Context c, List<Finding> out) {
    Host h = c.host();
    if (!h.isMac()) {
      out.add(finding(Status.SKIP, "host",
          "not a Mac: rclone and launchd are checked on the host only"));
      return;
    }
    out.add(h.hasCommand("rclone")
        ? finding(Status.OK, "rclone", "found on PATH")
        : finding(Status.WARN, "rclone", "not found on PATH (brew install rclone)"));
    out.add(h.launchdJobLoaded(SYNC_LABEL)
        ? finding(Status.OK, "launchd", SYNC_LABEL + " is loaded")
        : finding(Status.WARN, "launchd", SYNC_LABEL + " is not loaded (sync/install-launchd.sh)"));
  }
}
