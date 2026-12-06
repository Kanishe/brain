package brain;

import java.io.IOException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Machine facts that are not plain files. Faked in tests. */
public interface Host {
  boolean isMac();

  boolean hasCommand(String name);

  boolean launchdJobLoaded(String label);

  static Host system() {
    return new SystemHost();
  }
}

final class SystemHost implements Host {
  private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]+");

  @Override
  public boolean isMac() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
  }

  @Override
  public boolean hasCommand(String name) {
    return sh("command -v " + safe(name));
  }

  @Override
  public boolean launchdJobLoaded(String label) {
    return sh("launchctl print gui/$(id -u)/" + safe(label));
  }

  private static String safe(String s) {
    if (!SAFE.matcher(s).matches()) {
      throw new IllegalArgumentException("unsafe name: " + s);
    }
    return s;
  }

  private static boolean sh(String script) {
    try {
      Process p = new ProcessBuilder("sh", "-c", script + " >/dev/null 2>&1").start();
      return p.waitFor() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
