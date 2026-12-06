package brain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class DoctorTest {
  static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");

  record FakeHost(boolean mac, boolean rclone, boolean job) implements Host {
    public boolean isMac() {
      return mac;
    }

    public boolean hasCommand(String name) {
      return rclone;
    }

    public boolean launchdJobLoaded(String label) {
      return job;
    }
  }

  static final Host LINUX = new FakeHost(false, false, false);

  static Path vault(Path root) throws Exception {
    Path v = root.resolve("brain");
    Files.createDirectories(v.resolve("agent"));
    Files.writeString(v.resolve("agent/AGENTS.md"), "# rules\n");
    Init.initArea(v.resolve("work"), "work", "confidential", "", "<topic>", List.of());
    return v;
  }

  static Path home(Path root) throws Exception {
    return Files.createDirectories(root.resolve("home"));
  }

  static List<Doctor.Finding> run(Path home, Path vault, Host host) throws Exception {
    return Doctor.run(new Doctor.Context(home, vault, NOW, host));
  }

  static List<Doctor.Finding> of(List<Doctor.Finding> all, String check) {
    return all.stream().filter(f -> f.check().equals(check)).toList();
  }

  static Doctor.Finding one(List<Doctor.Finding> all, String check) {
    List<Doctor.Finding> l = of(all, check);
    assertEquals(1, l.size(), () -> check + ": " + all);
    return l.get(0);
  }

  // ---- vault

  @Test
  void healthyVaultHasNoFailures(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), vault(root), LINUX);
    assertFalse(Doctor.hasFailures(f), f.toString());
    assertEquals(Doctor.Status.OK, one(f, "vault").status());
    assertEquals(Doctor.Status.OK, one(f, "manifests").status());
    assertEquals(Doctor.Status.OK, one(f, "conflicts").status());
  }

  @Test
  void missingVaultFailsCleanly(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), root.resolve("nope"), LINUX);
    assertEquals(1, f.size(), f.toString());
    assertEquals(Doctor.Status.FAIL, f.get(0).status());
    assertEquals("vault", f.get(0).check());
    assertTrue(Doctor.hasFailures(f));
  }

  @Test
  void emptySharedRulesFileFails(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("agent/AGENTS.md"), "");
    assertEquals(Doctor.Status.FAIL, one(run(home(root), v, LINUX), "vault").status());
  }

  @Test
  void vaultPathWithSpacesAndCyrillicWorks(@TempDir Path root) throws Exception {
    Path v = root.resolve("мой brain");
    Files.createDirectories(v.resolve("agent"));
    Files.writeString(v.resolve("agent/AGENTS.md"), "# правила\n");
    Init.initArea(v.resolve("live"), "live", "personal", "", "<topic>", List.of());
    List<Doctor.Finding> f = run(home(root), v, LINUX);
    assertFalse(Doctor.hasFailures(f), f.toString());
    assertEquals(Doctor.Status.OK, one(f, "manifests").status());
  }

  // ---- manifests

  @Test
  void areaWithoutManifestWarnsButNonAreaDirsDoNot(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.createDirectories(v.resolve("live"));
    Files.createDirectories(v.resolve("tasks"));
    Files.createDirectories(v.resolve("templates"));
    Files.createDirectories(v.resolve(".obsidian"));
    List<Doctor.Finding> m = of(run(home(root), v, LINUX), "manifests");
    assertEquals(1, m.size(), m.toString());
    assertEquals(Doctor.Status.WARN, m.get(0).status());
    assertTrue(m.get(0).message().contains("live"));
  }

  @Test
  void invalidManifestFails(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("work/.brain.yml"), "schema_version: 1\narea: work\nsensitivity: secret\n");
    List<Doctor.Finding> m = of(run(home(root), v, LINUX), "manifests");
    assertTrue(m.stream().anyMatch(x -> x.status() == Doctor.Status.FAIL && x.message().contains("sensitivity")),
        m.toString());
  }

  @Test
  void unreadableYamlFailsInsteadOfThrowing(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("work/.brain.yml"), "a: [unclosed\n");
    List<Doctor.Finding> m = of(run(home(root), v, LINUX), "manifests");
    assertTrue(m.stream().anyMatch(x -> x.status() == Doctor.Status.FAIL), m.toString());
  }

  @Test
  void vaultWithNoAreasWarns(@TempDir Path root) throws Exception {
    Path v = root.resolve("brain");
    Files.createDirectories(v.resolve("agent"));
    Files.writeString(v.resolve("agent/AGENTS.md"), "# rules\n");
    assertEquals(Doctor.Status.WARN, one(run(home(root), v, LINUX), "manifests").status());
  }

  // ---- conflicts

  @Test
  void noteConflictFilesWarn(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("work/n1.conflict1.md"), "x");
    Files.writeString(v.resolve("work/n2.sync-conflict-20261201-120000-ABC.md"), "x");
    Doctor.Finding c = one(run(home(root), v, LINUX), "conflicts");
    assertEquals(Doctor.Status.WARN, c.status());
    assertTrue(c.message().contains("n1.conflict1.md"), c.message());
    assertTrue(c.message().contains("2 conflict"), c.message());
  }

  @Test
  void conflictInRulesFails(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("agent/AGENTS.conflict1.md"), "x");
    List<Doctor.Finding> c = of(run(home(root), v, LINUX), "conflicts");
    assertTrue(c.stream().anyMatch(x -> x.status() == Doctor.Status.FAIL
        && x.message().contains("AGENTS.conflict1.md")), c.toString());
  }

  @Test
  void harmlessAndHiddenConflictsAreIgnored(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("work/MOC.conflict1.md"), "x");
    Files.createDirectories(v.resolve(".obsidian"));
    Files.writeString(v.resolve(".obsidian/workspace.conflict1.json"), "x");
    assertEquals(Doctor.Status.OK, one(run(home(root), v, LINUX), "conflicts").status());
  }

  @Test
  @Timeout(10)
  void symlinkLoopDoesNotHang(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.createSymbolicLink(v.resolve("work/loop"), v);
    assertEquals(Doctor.Status.OK, one(run(home(root), v, LINUX), "conflicts").status());
  }

  // ---- formatting

  @Test
  void formatPrintsOneLinePerFindingAndASummary() {
    List<Doctor.Finding> f = List.of(
        new Doctor.Finding(Doctor.Status.OK, "vault", "/v"),
        new Doctor.Finding(Doctor.Status.WARN, "sync", "stale"),
        new Doctor.Finding(Doctor.Status.FAIL, "conflicts", "bad"),
        new Doctor.Finding(Doctor.Status.SKIP, "host", "not a Mac"));
    String out = Doctor.format(f);
    assertTrue(out.contains("OK   vault: /v\n"), out);
    assertTrue(out.contains("WARN sync: stale\n"), out);
    assertTrue(out.contains("FAIL conflicts: bad\n"), out);
    assertTrue(out.contains("SKIP host: not a Mac\n"), out);
    assertTrue(out.contains("1 ok, 1 warnings, 1 failures, 1 skipped\n"), out);
  }

  // ---- sync status

  static void status(Path v, String text) throws Exception {
    Files.writeString(v.resolve(".sync-status"), text + "\n");
  }

  @Test
  void missingSyncStatusWarns(@TempDir Path root) throws Exception {
    assertEquals(Doctor.Status.WARN, one(run(home(root), vault(root), LINUX), "sync").status());
  }

  @Test
  void freshSyncStatusIsOk(@TempDir Path root) throws Exception {
    Path v = vault(root);
    status(v, "2026-12-06T14:30:00+0300 ok"); // 11:30Z, 30 minutes before NOW
    Doctor.Finding s = one(run(home(root), v, LINUX), "sync");
    assertEquals(Doctor.Status.OK, s.status());
    assertTrue(s.message().contains("30 min"), s.message());
  }

  @Test
  void staleSyncStatusWarns(@TempDir Path root) throws Exception {
    Path v = vault(root);
    status(v, "2026-12-04T14:30:00+0300 ok");
    Doctor.Finding s = one(run(home(root), v, LINUX), "sync");
    assertEquals(Doctor.Status.WARN, s.status());
    assertTrue(s.message().contains("h ago"), s.message());
  }

  @Test
  void failedSyncStatusFails(@TempDir Path root) throws Exception {
    Path v = vault(root);
    status(v, "2026-12-06T14:30:00+0300 failed");
    assertEquals(Doctor.Status.FAIL, one(run(home(root), v, LINUX), "sync").status());
  }

  @Test
  void garbageSyncStatusWarnsInsteadOfThrowing(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.write(v.resolve(".sync-status"), new byte[] {(byte) 0xff, (byte) 0xfe, 0, 1});
    assertEquals(Doctor.Status.WARN, one(run(home(root), v, LINUX), "sync").status());
    status(v, "not a status at all");
    assertEquals(Doctor.Status.WARN, one(run(home(root), v, LINUX), "sync").status());
    status(v, "");
    assertEquals(Doctor.Status.WARN, one(run(home(root), v, LINUX), "sync").status());
  }

  // ---- adapters

  @Test
  void uninstalledClientsAreSkipped(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), vault(root), LINUX);
    for (String c : List.of("codex", "hermes", "claude")) {
      assertEquals(Doctor.Status.SKIP, one(f, "adapter " + c).status(), c);
    }
  }

  @Test
  void installedClientWithoutAdapterWarns(@TempDir Path root) throws Exception {
    Path h = home(root);
    Files.createDirectories(h.resolve(".codex"));
    Doctor.Finding a = one(run(h, vault(root), LINUX), "adapter codex");
    assertEquals(Doctor.Status.WARN, a.status());
    assertTrue(a.message().contains("brain connect codex"), a.message());
  }

  @Test
  void symlinkToSharedRulesIsOk(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".codex"));
    Files.createSymbolicLink(h.resolve(".codex/AGENTS.md"), v.resolve("agent/AGENTS.md"));
    assertEquals(Doctor.Status.OK, one(run(h, v, LINUX), "adapter codex").status());
  }

  @Test
  void relativeSymlinkToSharedRulesIsOk(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Path adapter = h.resolve(".codex/AGENTS.md");
    Files.createDirectories(adapter.getParent());
    Files.createSymbolicLink(adapter, adapter.getParent().relativize(v.resolve("agent/AGENTS.md")));
    assertEquals(Doctor.Status.OK, one(run(h, v, LINUX), "adapter codex").status());
  }

  @Test
  void danglingSymlinkFails(@TempDir Path root) throws Exception {
    Path h = home(root);
    Files.createDirectories(h.resolve(".codex"));
    Files.createSymbolicLink(h.resolve(".codex/AGENTS.md"), h.resolve("nowhere.md"));
    Doctor.Finding a = one(run(h, vault(root), LINUX), "adapter codex");
    assertEquals(Doctor.Status.FAIL, a.status());
    assertTrue(a.message().contains("dangling"), a.message());
  }

  @Test
  void symlinkToSomethingElseFails(@TempDir Path root) throws Exception {
    Path h = home(root);
    Files.createDirectories(h.resolve(".codex"));
    Files.writeString(h.resolve("other.md"), "other");
    Files.createSymbolicLink(h.resolve(".codex/AGENTS.md"), h.resolve("other.md"));
    Doctor.Finding a = one(run(h, vault(root), LINUX), "adapter codex");
    assertEquals(Doctor.Status.FAIL, a.status());
    assertTrue(a.message().contains("points to"), a.message());
  }

  @Test
  void identicalCopyWarnsAndDifferentCopyFails(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".codex"));
    Files.copy(v.resolve("agent/AGENTS.md"), h.resolve(".codex/AGENTS.md"));
    assertEquals(Doctor.Status.WARN, one(run(h, v, LINUX), "adapter codex").status());
    Files.writeString(h.resolve(".codex/AGENTS.md"), "my own rules\n");
    assertEquals(Doctor.Status.FAIL, one(run(h, v, LINUX), "adapter codex").status());
  }

  @Test
  void hermesAdapterLivesDirectlyInHome(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".hermes"));
    Files.createSymbolicLink(h.resolve("AGENTS.md"), v.resolve("agent/AGENTS.md"));
    assertEquals(Doctor.Status.OK, one(run(h, v, LINUX), "adapter hermes").status());
  }

  @Test
  void claudeAdapterNeedsTheImportLine(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".claude"));
    assertEquals(Doctor.Status.WARN, one(run(h, v, LINUX), "adapter claude").status());
    Files.writeString(h.resolve(".claude/CLAUDE.md"), "# my rules\n");
    assertEquals(Doctor.Status.FAIL, one(run(h, v, LINUX), "adapter claude").status());
    Files.writeString(h.resolve(".claude/CLAUDE.md"), "# my rules\n\n  @" + v.resolve("agent/AGENTS.md") + "  \n");
    assertEquals(Doctor.Status.OK, one(run(h, v, LINUX), "adapter claude").status());
  }

  // ---- host tools

  @Test
  void nonMacSkipsHostChecks(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), vault(root), LINUX);
    assertEquals(Doctor.Status.SKIP, one(f, "host").status());
    assertTrue(of(f, "rclone").isEmpty());
  }

  @Test
  void macWithoutRcloneOrJobWarns(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), vault(root), new FakeHost(true, false, false));
    assertEquals(Doctor.Status.WARN, one(f, "rclone").status());
    assertEquals(Doctor.Status.WARN, one(f, "launchd").status());
    assertFalse(Doctor.hasFailures(f), f.toString());
  }

  @Test
  void macWithRcloneAndJobIsOk(@TempDir Path root) throws Exception {
    List<Doctor.Finding> f = run(home(root), vault(root), new FakeHost(true, true, true));
    assertEquals(Doctor.Status.OK, one(f, "rclone").status());
    assertEquals(Doctor.Status.OK, one(f, "launchd").status());
  }

  // ---- review fixes

  @Test
  void symlinkedVaultStillFindsConflicts(@TempDir Path root) throws Exception {
    Path real = vault(root);
    Files.writeString(real.resolve("agent/AGENTS.sync-conflict-1.md"), "x");
    Path link = root.resolve("link-to-brain");
    Files.createSymbolicLink(link, real);
    List<Doctor.Finding> c = of(run(home(root), link, LINUX), "conflicts");
    assertTrue(c.stream().anyMatch(f -> f.status() == Doctor.Status.FAIL), c.toString());
  }

  @Test
  void unreadableAdapterIsOneFailNotAWholeReportLoss(@TempDir Path root) throws Exception {
    Path h = home(root);
    Path v = vault(root);
    Files.createDirectories(h.resolve(".claude"));
    Files.write(h.resolve(".claude/CLAUDE.md"), new byte[] {(byte) 0xff, (byte) 0xfe, '@', 'x'});
    Files.createDirectories(h.resolve(".codex/AGENTS.md"));
    List<Doctor.Finding> f = run(h, v, LINUX);
    assertEquals(Doctor.Status.FAIL, one(f, "adapter claude").status());
    assertEquals(Doctor.Status.FAIL, one(f, "adapter codex").status());
    assertEquals(Doctor.Status.OK, one(f, "vault").status());
  }

  @Test
  void danglingClaudeSymlinkFails(@TempDir Path root) throws Exception {
    Path h = home(root);
    Files.createDirectories(h.resolve(".claude"));
    Files.createSymbolicLink(h.resolve(".claude/CLAUDE.md"), h.resolve("nowhere.md"));
    Doctor.Finding a = one(run(h, vault(root), LINUX), "adapter claude");
    assertEquals(Doctor.Status.FAIL, a.status());
    assertTrue(a.message().contains("dangling"), a.message());
  }

  @Test
  void conflictPatternDoesNotMatchOrdinaryWords(@TempDir Path root) throws Exception {
    Path v = vault(root);
    Files.writeString(v.resolve("work/my.conflicting-views.md"), "x");
    Files.writeString(v.resolve("work/the.conflict-of-interest.md"), "x");
    assertEquals(Doctor.Status.OK, one(run(home(root), v, LINUX), "conflicts").status());
  }
}
