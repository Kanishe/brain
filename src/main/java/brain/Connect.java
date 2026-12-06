package brain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Give one client the shared rules. Creates a missing adapter; never overwrites or edits one. */
public final class Connect {
  private Connect() {}

  public enum Outcome { CREATED, UNCHANGED, REFUSED }

  public record Result(Outcome outcome, String message) {}

  public static Result connect(String client, Path home, Path vault) throws IOException {
    Machine.Client cl = Machine.client(client, home)
        .orElseThrow(() -> new IllegalArgumentException("unknown client: " + client));
    Path canonical = Machine.canonical(vault);
    if (!Files.isRegularFile(canonical) || Files.size(canonical) == 0) {
      return refused("shared rules missing or empty: " + canonical + " (sync the vault first)");
    }
    return cl.kind() == Machine.Kind.SYMLINK
        ? linkAdapter(cl.adapter(), canonical)
        : importAdapter(cl.adapter(), vault);
  }

  private static Result linkAdapter(Path a, Path canonical) throws IOException {
    if (Files.exists(a, LinkOption.NOFOLLOW_LINKS)) {
      boolean resolves = Files.exists(a);
      if (resolves && Files.isSameFile(a, canonical)) {
        return new Result(Outcome.UNCHANGED, a + " already provides the shared rules");
      }
      if (resolves && !Files.isSymbolicLink(a) && Files.mismatch(a, canonical) == -1L) {
        return new Result(Outcome.UNCHANGED,
            a + " is an identical copy; left as is (a symlink would follow later edits)");
      }
      return refused(a + " already exists and is not the shared rules; left untouched. Compare: diff "
          + a + " " + canonical + ". To replace it, move it away and run this again.");
    }
    Files.createDirectories(a.getParent());
    Files.createSymbolicLink(a, canonical);
    return new Result(Outcome.CREATED, a + " -> " + canonical);
  }

  private static Result importAdapter(Path a, Path vault) throws IOException {
    String line = Machine.importLine(vault);
    if (!Files.exists(a, LinkOption.NOFOLLOW_LINKS)) {
      Files.createDirectories(a.getParent());
      Files.writeString(a, line + "\n", StandardOpenOption.CREATE_NEW); // never truncate a file that appeared meanwhile
      return new Result(Outcome.CREATED, a + " now imports " + Machine.canonical(vault));
    }
    if (Files.isRegularFile(a) && Files.readAllLines(a).stream().anyMatch(l -> l.strip().equals(line))) {
      return new Result(Outcome.UNCHANGED, a + " already imports the shared rules");
    }
    return refused(a + " exists without the import; left untouched. Add this line yourself: " + line);
  }

  private static Result refused(String message) {
    return new Result(Outcome.REFUSED, message);
  }
}
