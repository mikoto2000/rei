package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentBoot.require;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;

/** One positive grant per request generation. Observations may only shorten or end it. */
public final class ImplementationLifetime {
  private final Path directory;
  private final HashMap<String, Window> clocks = new HashMap<>();

  private record Window(long tick, long remaining) {}

  public enum State {
    CURRENT,
    EXPIRED,
    REVOKED
  }

  ImplementationLifetime(Path directory) {
    this.directory = directory;
  }

  private Path path(String key) {
    require(key.matches("[0-9a-f]{64}"));
    return directory.resolve("implementation-lifetime-" + key);
  }

  synchronized void begin(String key, String image, long wall, long limit, long tick) {
    require(image.matches("[0-9a-f]{64}") && wall >= 0 && limit > wall);
    try (var out =
        FileChannel.open(path(key), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      ParentBoot.write(out, image + " " + wall);
      clocks.put(key, new Window(tick, TimeUnit.MILLISECONDS.toNanos(limit - wall)));
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot bind generation", failure);
    }
  }

  // A lost marker never reopens a generation or licenses reconstruction of the missing proof.
  public enum StopStage {
    OPEN,
    REQUESTED,
    CONFIRMED
  }

  synchronized StopStage stopStage(String key, StopStage advance) {
    var file = path(key);
    try {
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return StopStage.OPEN;
      require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 128);
      String record = Files.readString(file);
      var stage =
          record.endsWith(" CONFIRMED")
              ? StopStage.CONFIRMED
              : record.endsWith(" REQUESTED") ? StopStage.REQUESTED : StopStage.OPEN;
      if (advance.ordinal() <= stage.ordinal()) return stage;
      require(advance.ordinal() == stage.ordinal() + 1);
      try (var out = FileChannel.open(file, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) {
        ParentBoot.write(out, " " + advance.name());
      }
      return advance;
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot verify stop", failure);
    }
  }

  /** Sample clocks inside the lock so parallel observations cannot arrive in reverse order. */
  public synchronized State observe(
      String key,
      String image,
      long expires,
      java.time.Clock clock,
      java.util.function.LongSupplier ticks,
      boolean authorized) {
    var file = path(key);
    try {
      require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 128);
      String[] parts = Files.readString(file).split(" ", -1);
      require(parts.length >= 2 && parts[0].equals(image));
      if (parts.length == 3) {
        require(parts[2].equals("EXPIRED") || parts[2].equals("REVOKED"));
        clocks.put(key, new Window(0, 0));
        return State.valueOf(parts[2]);
      }
      require(parts.length == 2);
      long issued = Long.parseLong(parts[1]);
      long now = clock.millis();
      long tick = ticks.getAsLong();
      long remaining =
          now >= issued && expires > now ? TimeUnit.MILLISECONDS.toNanos(expires - now) : 0;
      Window previous = clocks.get(key);
      if (previous != null) {
        long elapsed = tick - previous.tick();
        remaining =
            elapsed < 0 || elapsed >= previous.remaining()
                ? 0
                : Math.min(remaining, previous.remaining() - elapsed);
      }
      if (authorized && remaining > 0) {
        clocks.put(key, new Window(tick, remaining));
        return State.CURRENT;
      }
      // A write failure cannot leave the in-process window open. Never create a missing file.
      clocks.put(key, new Window(tick, 0));
      var end = authorized ? State.EXPIRED : State.REVOKED;
      try (var out = FileChannel.open(file, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS)) {
        ParentBoot.write(out, " " + end.name());
      }
      return end;
    } catch (IOException failure) {
      clocks.put(key, new Window(0, 0));
      throw new IllegalStateException("Cannot verify generation", failure);
    }
  }
}
