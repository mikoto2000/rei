package dev.mikoto2000.rei.storage;

import static dev.mikoto2000.rei.storage.ParentBoot.require;

import com.sun.jna.Memory;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Identity of the actual owner lock. Only a private NTFS or Linux local installation is eligible.
 */
final class ParentOwnerLock implements AutoCloseable {
  private static final Set<String> OWNERS = ConcurrentHashMap.newKeySet();
  private final String key;
  private final Path owner;
  private final FileChannel channel;
  private final FileLock lock;
  private final Windows pin;

  ParentOwnerLock(Path path) throws IOException {
    owner = path;
    key = identity(owner);
    // Even closing a failed second open through an alias could unlock this JVM on POSIX.
    require(OWNERS.add(key));
    try {
      pin = windows() ? new Windows(owner, true) : null;
      try {
        if (pin != null) require(key.equals(pin.id()));
        channel =
            FileChannel.open(
                owner,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        try {
          // Correlate the live lock in /proc/locks with this acquisition, even within one PID.
          long length = 1024 + (UUID.randomUUID().getMostSignificantBits() & 0x3fff_ffff_ffffL);
          lock = channel.tryLock(0, length, false);
          require(lock != null);
          verify();
        } catch (IOException | RuntimeException | Error e) {
          channel.close();
          throw e;
        }
      } catch (IOException | RuntimeException | Error e) {
        if (pin != null) pin.close();
        throw e;
      }
    } catch (IOException | RuntimeException | Error e) {
      OWNERS.remove(key);
      throw e;
    }
  }

  private static boolean windows() {
    return java.io.File.separatorChar == '\\';
  }

  static String identity(Path path) throws IOException {
    require(
        path.getFileSystem() == java.nio.file.FileSystems.getDefault()
            && path.equals(path.toRealPath())
            && !Files.isSymbolicLink(path));
    if (windows()) {
      try (var handle = new Windows(path, false)) {
        return handle.id();
      }
    }
    require(
        "Linux".equals(System.getProperty("os.name"))
            && Files.getFileStore(path).type().matches("ext[234]|xfs|btrfs|tmpfs|overlay"));
    var attrs = Files.readAttributes(path, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS);
    long dev = (Long) attrs.get("dev");
    long major = ((dev >> 8) & 0xfffL) | ((dev >>> 32) & 0xfffff000L);
    long minor = (dev & 0xffL) | ((dev >>> 12) & 0xffffff00L);
    return String.format(
        java.util.Locale.ROOT,
        "%02x:%02x:%s",
        major,
        minor,
        Long.toUnsignedString((Long) attrs.get("ino")));
  }

  // FileStandardInfo includes NumberOfLinks (DWORD) at offset 16.
  static void requirePrivateFile(Path path) throws IOException {
    if (windows()) {
      try (var file = new Windows(path, false);
          var info = new Memory(24)) {
        require(
            Kernel32.INSTANCE.GetFileInformationByHandleEx(
                    file.handle, 1, info, new WinDef.DWORD(24))
                && info.getInt(16) == 1);
      }
    } else {
      require(
          Integer.valueOf(1)
              .equals(
                  Files.getAttribute(path, "unix:nlink", java.nio.file.LinkOption.NOFOLLOW_LINKS)));
    }
  }

  String binding(Path storage, Path independent) throws IOException {
    return ParentActivation.digest(
        List.of(
            "parent/v1",
            key,
            identity(java.util.Objects.requireNonNull(storage.getParent())),
            identity(storage),
            identity(independent),
            identity(independent.resolve("installation"))));
  }

  void verify() throws IOException {
    require(
        channel.isOpen()
            && lock.isValid()
            && lock.channel() == channel
            && key.equals(identity(owner)));
    if (pin != null) {
      require(key.equals(pin.id()));
      return;
    }
    // No secondary open of the locked inode. A Java FileLock can outlive a lost POSIX lock.
    String pid = Long.toString(ProcessHandle.current().pid());
    String last = Long.toString(lock.size() - 1);
    try (var lines = Files.lines(Path.of("/proc/locks"))) {
      require(
          lines
              .map(line -> line.trim().split("\\s+"))
              .anyMatch(p ->
                  p.length == 8
                      && "POSIX".equals(p[1])
                      && "WRITE".equals(p[3])
                      && pid.equals(p[4])
                      && key.equals(p[5])
                      && "0".equals(p[6])
                      && last.equals(p[7])));
    }
  }

  long size() throws IOException {
    return channel.size();
  }

  void initialize(String value) throws IOException {
    ParentBoot.write(channel, value);
  }

  String readOwner() throws IOException {
    require(channel.size() == 64);
    var b = java.nio.ByteBuffer.allocate(64);
    while (b.hasRemaining())
      if (channel.read(b, b.position()) <= 0) throw new IOException("Missing installation owner");
    return new String(b.array(), java.nio.charset.StandardCharsets.US_ASCII);
  }

  @Override
  public void close() throws IOException {
    try {
      channel.close();
    } finally {
      if (pin != null) pin.close();
      OWNERS.remove(key);
    }
  }

  private static final class Windows implements AutoCloseable {
    private final WinNT.HANDLE handle;

    Windows(Path path, boolean keep) throws IOException {
      var drive = java.util.Objects.requireNonNull(path.getRoot()).toString();
      require(
          drive.length() == 3
              && Kernel32.INSTANCE.GetDriveType(drive) == WinBase.DRIVE_FIXED
              && "NTFS".equalsIgnoreCase(Files.getFileStore(path).type()));
      // Deny FILE_SHARE_DELETE from before the FileChannel open until after its close.
      int share =
          WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | (keep ? 0 : WinNT.FILE_SHARE_DELETE);
      handle =
          Kernel32.INSTANCE.CreateFile(
              path.toString(),
              keep ? WinNT.GENERIC_READ : WinNT.FILE_READ_ATTRIBUTES,
              share,
              null,
              WinNT.OPEN_EXISTING,
              WinNT.FILE_FLAG_BACKUP_SEMANTICS | WinNT.FILE_FLAG_OPEN_REPARSE_POINT,
              null);
      require(!WinBase.INVALID_HANDLE_VALUE.equals(handle));
    }

    String id() {
      // FileIdInfo = volume serial number (8 bytes) plus FILE_ID_128 (16 bytes).
      try (var info = new Memory(24)) {
        require(
            Kernel32.INSTANCE.GetFileInformationByHandleEx(handle, 18, info, new WinDef.DWORD(24)));
        return HexFormat.of().formatHex(info.getByteArray(0, 24));
      }
    }

    @Override
    public void close() {
      require(Kernel32.INSTANCE.CloseHandle(handle));
    }
  }
}
