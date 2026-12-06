package brain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class MachineTest {
  private static final Path HOME = Path.of("/home/u");

  @Test
  void vaultFlagWinsOverEnvAndDefault() {
    assertEquals(Path.of("/v/flag"), Machine.vault("/v/flag", "/v/env", HOME));
  }

  @Test
  void envIsUsedWhenNoFlag() {
    assertEquals(Path.of("/v/env"), Machine.vault(null, "/v/env", HOME));
  }

  @Test
  void blankEnvIsIgnored() {
    assertEquals(Path.of("/home/u/brain"), Machine.vault(null, "  ", HOME));
  }

  @Test
  void defaultVaultIsBrainUnderHome() {
    assertEquals(Path.of("/home/u/brain"), Machine.vault(null, null, HOME));
  }

  @Test
  void vaultIsNormalized() {
    assertEquals(Path.of("/v/my brain"), Machine.vault("/v/my brain/", null, HOME));
    assertEquals(Path.of("/v/мой мозг"), Machine.vault("/v/x/../мой мозг/", null, HOME));
  }

  @Test
  void homeFlagWinsAndIsNormalized() {
    assertEquals(Path.of("/h/a"), Machine.home("/h/b/../a/"));
    assertTrue(Machine.home(null).isAbsolute());
  }

  @Test
  void canonicalAndImportLine() {
    assertEquals(Path.of("/v/agent/AGENTS.md"), Machine.canonical(Path.of("/v")));
    assertEquals("@/v/agent/AGENTS.md", Machine.importLine(Path.of("/v")));
  }

  @Test
  void knowsThreeClients() {
    List<String> names = Machine.clients(HOME).stream().map(Machine.Client::name).toList();
    assertEquals(List.of("codex", "hermes", "claude"), names);
    assertEquals(HOME.resolve(".codex/AGENTS.md"), Machine.client("codex", HOME).orElseThrow().adapter());
    assertEquals(HOME.resolve("AGENTS.md"), Machine.client("hermes", HOME).orElseThrow().adapter());
    assertEquals(HOME.resolve(".claude/CLAUDE.md"), Machine.client("claude", HOME).orElseThrow().adapter());
    assertTrue(Machine.client("deepseek", HOME).isEmpty());
  }
}
