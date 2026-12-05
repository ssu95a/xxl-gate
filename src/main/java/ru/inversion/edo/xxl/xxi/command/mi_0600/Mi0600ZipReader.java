package ru.inversion.edo.xxl.xxi.command.mi_0600;

import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.sql.Blob;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

final class Mi0600ZipReader
{
   private Mi0600ZipReader() {}

   static List<String> fileNames(Blob blob, long length) throws IOException
   {
      try (var source = new BlobChannel(blob, length)) {
         return fileNames(source);
      }
   }

   static List<String> fileNames(byte[] bytes) throws IOException
   {
      try (var source = new SeekableInMemoryByteChannel(bytes)) {
         return fileNames(source);
      }
   }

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
                  MI_0600_Repository.validateZipEntryName(fileName);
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

   /** Читает Oracle BLOB окнами: поиск конца ZIP идёт с конца архива. */
   private static final class BlobChannel implements SeekableByteChannel
   {
      private static final int WINDOW_BYTES = 64 * 1024;
      private final Blob blob;
      private final long length;
      private long position;
      private long windowStart = -1;
      private byte[] window = new byte[0];
      private boolean open = true;

      private BlobChannel(Blob blob, long length)
      {
         this.blob = blob;
         this.length = length;
      }

      @Override public int read(ByteBuffer target) throws IOException
      {
         ensureOpen();
         if (!target.hasRemaining())
            return 0;
         if (position >= length)
            return -1;

         if (position < windowStart || position - windowStart >= window.length)
            readWindow();

         int offset = (int) (position - windowStart);
         int count = Math.min(target.remaining(), window.length - offset);
         target.put(window, offset, count);
         position += count;
         return count;
      }

      private void readWindow()
      {
         long start = position - position % WINDOW_BYTES;
         int count = (int) Math.min(length - start, WINDOW_BYTES);
         try {
            byte[] data = blob.getBytes(start + 1, count);
            if (data.length != count)
               throw new IllegalStateException("MI_0600 ZIP BLOB ended before its reported length");
            window = data;
            windowStart = start;
         }
         catch (SQLException failure) {
            throw new IllegalStateException("MI_0600 could not read ZIP BLOB", failure);
         }
      }

      @Override public long position() throws IOException
      {
         ensureOpen();
         return position;
      }

      @Override public SeekableByteChannel position(long nextPosition) throws IOException
      {
         ensureOpen();
         if (nextPosition < 0)
            throw new IllegalArgumentException("Negative ZIP position: " + nextPosition);
         position = nextPosition;
         return this;
      }

      @Override public long size() throws IOException
      {
         ensureOpen();
         return length;
      }

      @Override public int write(ByteBuffer source) { throw new NonWritableChannelException(); }
      @Override public SeekableByteChannel truncate(long size) { throw new NonWritableChannelException(); }
      @Override public boolean isOpen() { return open; }

      @Override public void close()
      {
         if (!open)
            return;

         open = false;
         try {
            blob.free();
         }
         catch (SQLException failure) {
            throw new IllegalStateException("MI_0600 could not free ZIP BLOB", failure);
         }
      }

      private void ensureOpen() throws ClosedChannelException
      {
         if (!open)
            throw new ClosedChannelException();
      }
   }
}
