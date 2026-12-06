package brain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConnectTest {
  static Path vault(Path root) throws Exception {
    Path v = root.resolve("мой brain");
    Files.createDirectories(v.resolve("agent"));
    Files.writeString(v.resolve("agent/AGENTS.md"), "# rules\n");
    return v;
  }

  static Path home(Path root) throws Exception {
    return Files.createDirectories(root.resolve("home"));
  }

  @Test
  void createsSymlinkAndItsParentDirectory(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Connect.Result r = Connect.connect("codex", h, v);
    assertEquals(Connect.Outcome.CREATED, r.outcome(), r.message());
    Path adapter = h.resolve(".codex/AGENTS.md");
    assertTrue(Files.isSymbolicLink(adapter));
    assertTrue(Files.isSameFile(adapter, v.resolve("agent/AGENTS.md")));
  }

  @Test
  void secondRunIsUnchanged(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Connect.connect("hermes", h, v);
    Connect.Result again = Connect.connect("hermes", h, v);
    assertEquals(Connect.Outcome.UNCHANGED, again.outcome(), again.message());
    assertTrue(Files.isSymbolicLink(h.resolve("AGENTS.md")));
  }

  @Test
  void relativeSymlinkToTheRulesCountsAsConnected(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createDirectories(adapter.getParent());
    Files.createSymbolicLink(adapter, adapter.getParent().relativize(v.resolve("agent/AGENTS.md")));
    assertEquals(Connect.Outcome.UNCHANGED, Connect.connect("codex", h, v).outcome());
  }

  @Test
  void differentExistingFileIsNeverOverwritten(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createDirectories(adapter.getParent());
    Files.writeString(adapter, "my own rules\n");
    Connect.Result r = Connect.connect("codex", h, v);
    assertEquals(Connect.Outcome.REFUSED, r.outcome());
    assertTrue(r.message().contains("diff"), r.message());
    assertEquals("my own rules\n", Files.readString(adapter));
    assertFalse(Files.isSymbolicLink(adapter));
  }

  @Test
  void identicalCopyIsLeftAsIs(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createDirectories(adapter.getParent());
    Files.copy(v.resolve("agent/AGENTS.md"), adapter);
    Connect.Result r = Connect.connect("codex", h, v);
    assertEquals(Connect.Outcome.UNCHANGED, r.outcome(), r.message());
    assertFalse(Files.isSymbolicLink(adapter));
  }

  @Test
  void symlinkToSomethingElseIsRefusedAndKept(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".codex"));
    Files.writeString(h.resolve("other.md"), "other");
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createSymbolicLink(adapter, h.resolve("other.md"));
    assertEquals(Connect.Outcome.REFUSED, Connect.connect("codex", h, v).outcome());
    assertEquals(h.resolve("other.md"), Files.readSymbolicLink(adapter));
  }

  @Test
  void danglingSymlinkIsRefused(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".codex"));
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createSymbolicLink(adapter, h.resolve("nowhere.md"));
    assertEquals(Connect.Outcome.REFUSED, Connect.connect("codex", h, v).outcome());
    assertEquals(h.resolve("nowhere.md"), Files.readSymbolicLink(adapter));
  }

  @Test
  void missingSharedRulesRefusesAndCreatesNothing(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = root.resolve("empty-vault");
    Files.createDirectories(v);
    Connect.Result r = Connect.connect("codex", h, v);
    assertEquals(Connect.Outcome.REFUSED, r.outcome());
    assertFalse(Files.exists(h.resolve(".codex")));
  }

  @Test
  void unknownClientThrows(@TempDir Path root) throws Exception {
    assertThrows(IllegalArgumentException.class, () -> Connect.connect("deepseek", home(root), vault(root)));
  }

  @Test
  void claudeGetsAnImportLineWhenNoFileExists(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Connect.Result r = Connect.connect("claude", h, v);
    assertEquals(Connect.Outcome.CREATED, r.outcome(), r.message());
    assertEquals(List.of("@" + v.resolve("agent/AGENTS.md")), Files.readAllLines(h.resolve(".claude/CLAUDE.md")));
    assertEquals(Connect.Outcome.UNCHANGED, Connect.connect("claude", h, v).outcome());
  }

  @Test
  void claudeFileWithoutTheImportIsNotEdited(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".claude"));
    Files.writeString(h.resolve(".claude/CLAUDE.md"), "# mine\n");
    Connect.Result r = Connect.connect("claude", h, v);
    assertEquals(Connect.Outcome.REFUSED, r.outcome());
    assertTrue(r.message().contains("@" + v.resolve("agent/AGENTS.md")), r.message());
    assertEquals("# mine\n", Files.readString(h.resolve(".claude/CLAUDE.md")));
  }
}
