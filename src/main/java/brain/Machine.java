package brain;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Where this machine keeps the shared rules and each client's adapter file. */
final class Machine {
  private Machine() {}

  enum Kind { SYMLINK, IMPORT_LINE }

  /**
   * marker: exists only when the client is installed; adapter: the file that must carry the
   * shared rules; kind: how the adapter points at them.
   */
  record Client(String name, Path marker, Path adapter, Kind kind) {}

  static List<Client> clients(Path home) {
    return List.of(
        new Client("codex", home.resolve(".codex"), home.resolve(".codex/AGENTS.md"), Kind.SYMLINK),
        new Client("hermes", home.resolve(".hermes"), home.resolve("AGENTS.md"), Kind.SYMLINK),
        new Client("claude", home.resolve(".claude"), home.resolve(".claude/CLAUDE.md"), Kind.IMPORT_LINE));
  }

  static Optional<Client> client(String name, Path home) {
    return clients(home).stream().filter(c -> c.name().equals(name)).findFirst();
  }

  static Path home(String flag) {
    String h = flag != null ? flag : System.getProperty("user.home");
    return Path.of(h).toAbsolutePath().normalize();
  }

  /** --vault wins, then BRAIN_VAULT, then ~/brain. */
  static Path vault(String flag, String env, Path home) {
    String v = flag != null ? flag : (env != null && !env.isBlank() ? env : null);
    return (v != null ? Path.of(v) : home.resolve("brain")).toAbsolutePath().normalize();
  }

  static Path canonical(Path vault) {
    return vault.resolve("agent/AGENTS.md");
  }

  static String importLine(Path vault) {
    return "@" + canonical(vault);
  }
}
