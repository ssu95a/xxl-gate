package ru.inversion.edo.xxl.xxi.command.mi_0600;

import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * ВС 602/604/612, MI -> XXL. Проверка ZIP перед записью в БД.
 * Сверяет структуру и CRC. Извлекает имена в памяти, исходные байты остаются неизменными.
 */
final class Mi0600ZipReader
{
   /** Утилита анализа ZIP без собственного состояния. */
   private Mi0600ZipReader() {}

   /** Возвращает имя на каждую файловую запись. Одинаковые имена из разных каталогов сохраняются. */
   static List<String> fileNames(byte[] bytes) throws IOException
   {
      try (var source = new SeekableInMemoryByteChannel(bytes)) {
         return fileNames(source);
      }
   }

   /** Сверяет локальные записи с центральным каталогом и проверяет пути. */
   private static List<String> fileNames(SeekableByteChannel source) throws IOException
   {
      List<String> names = new ArrayList<>();
      Set<Path> paths = new HashSet<>();

      try (var archive = ZipFile.builder().setSeekableByteChannel(source)
            .setUseUnicodeExtraFields(false).get()) {
         var centralEntries = archive.getEntriesInPhysicalOrder();
         source.position(0);

         try (var zip = new ZipInputStream(new BufferedInputStream(Channels.newInputStream(source)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
               String name = entry.getName().replace('\\', '/');
               Path path = Path.of(name).normalize();
               if (name.isBlank() || path.isAbsolute() || name.length() > 1 && name.charAt(1) == ':'
                     || path.startsWith("..") || path.toString().isBlank() || !paths.add(path))
                  throw new ZipException("MI_0600 unsafe or duplicate ZIP entry: " + entry.getName());

               if (!centralEntries.hasMoreElements())
                  throw new ZipException("MI_0600 ZIP entry is missing from the central directory");
               var central = centralEntries.nextElement();
               if (!name.equals(central.getName().replace('\\', '/')) || entry.getMethod() != central.getMethod())
                  throw new ZipException("MI_0600 ZIP local header and central directory disagree: " + name);

               // ZipInputStream проверяет CRC при чтении записи до конца.
               zip.transferTo(OutputStream.nullOutputStream());
               if (entry.getSize() != central.getSize() || entry.getCompressedSize() != central.getCompressedSize()
                     || entry.getCrc() != central.getCrc())
                  throw new ZipException("MI_0600 ZIP entry metadata disagrees with the central directory: " + name);

               if (!entry.isDirectory()) {
                  String fileName = path.getFileName().toString().trim();
                  validateZipEntryName(fileName);
                  names.add(fileName);
               }
            }
         }

         if (centralEntries.hasMoreElements())
            throw new ZipException("MI_0600 ZIP contains an entry without a local header");
      }

      if (names.isEmpty())
         throw new ZipException("MI_0600 ZIP contains no files");

      return names;
   }

   /** Проверяет базовое имя, передаваемое в MI_0600_F. */
   private static void validateZipEntryName(String name) throws ZipException
   {
      if (name == null || name.isBlank() || name.length() > 300 ||
            name.equals(".") || name.equals("..") ||
            name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 ||
            name.indexOf('\0') >= 0)
         throw new ZipException("MI_0600 unsafe ZIP filename: " + name);
   }
}
