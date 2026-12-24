package dev.mikoto2000.rei.core.datasource;

import com.sun.jna.Memory;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HexFormat;

/** File identity across separate SQLite connections, including the native file ID on Windows. */
public record DatabaseFileIdentity(Path path, Object key) {
  public static DatabaseFileIdentity read(Path file) throws IOException {
    var path = file.toRealPath();
    Object key =
        Platform.isWindows()
            ? windowsFileId(path)
            : Files.readAttributes(path, BasicFileAttributes.class).fileKey();
    if (key == null) throw new IOException("Database file identity unavailable");
    return new DatabaseFileIdentity(path, key);
  }

  private static String windowsFileId(Path path) throws IOException {
    var kernel = Kernel32.INSTANCE;
    var handle =
        kernel.CreateFile(
            path.toString(),
            WinNT.FILE_READ_ATTRIBUTES,
            WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | WinNT.FILE_SHARE_DELETE,
            null,
            WinNT.OPEN_EXISTING,
            WinNT.FILE_FLAG_OPEN_REPARSE_POINT,
            null);
    if (WinBase.INVALID_HANDLE_VALUE.equals(handle))
      throw new IOException("Could not open database file attributes");
    try (var info = new Memory(24)) {
      // FileIdInfo includes the 8-byte volume serial number and 16-byte file ID.
      if (!kernel.GetFileInformationByHandleEx(handle, 18, info, new WinDef.DWORD(24)))
        throw new IOException("Could not read database file identity");
      return HexFormat.of().formatHex(info.getByteArray(0, 24));
    } finally {
      kernel.CloseHandle(handle);
    }
  }
}
