package brain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HostTest {
  @Test
  void findsAShellButNotANonsenseCommand() {
    Host h = Host.system();
    assertTrue(h.hasCommand("sh"));
    assertFalse(h.hasCommand("definitely-not-a-command-xyz"));
  }

  @Test
  void rejectsNamesThatCouldInjectShell() {
    Host h = Host.system();
    assertThrows(IllegalArgumentException.class, () -> h.hasCommand("sh; rm -rf /"));
    assertThrows(IllegalArgumentException.class, () -> h.launchdJobLoaded("a b"));
  }

  @Test
  void unloadedJobIsFalseEverywhere() {
    assertFalse(Host.system().launchdJobLoaded("com.brain.no-such-job-xyz"));
  }
}
