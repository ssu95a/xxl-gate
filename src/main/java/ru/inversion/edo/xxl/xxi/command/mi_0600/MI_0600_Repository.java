package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.dataset.ParametersByName;
import ru.inversion.dataset.SQLDataSet;
import ru.inversion.dataset.impl.XXIDsDao;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.edo.xxl.xxi.repo.InfRole;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;
import ru.inversion.utils.io.RawBAOS;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.Writer;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Доступ к общему MI_0600 для Oracle и PostgreSQL.
 * <p>
 * Исходящий поток:
 * NI_OUTFILES -> ZIP в памяти -> MI_0600_Api.create_Request -> rec_state='1'.
 * Одна транзакция на ZIP, публикация только после COMMIT.
 * <p>
 * Входящий поток регистрируется через createIncomingRequest(...).
 */
@Repository
@RequiredArgsConstructor
@Slf4j
public class MI_0600_Repository
{
   public record CreateResult(long reqId, long itmId, boolean existing) { }
   public record IncomingResult(long reqId, long itmId, int fileCount) { }

   private record SourceFile(long intId, String filename) { }
   private record IncomingArchive(long size, List<String> fileNames) { }
   private record CapturedZip(byte[] bytes, List<SourceFile> files)
   {
      List<String> fileNames()
      {
         return files.stream().map(SourceFile::filename).toList();
      }
   }
   private record CaptureReceipt(int fileCount, long reqId, long itmId, int zipBytes) { }

   private static final URL DEF_XML = MI_0600_Repository.class.getResource("plsql/def.xml");
   private static final String CREATE_CALL_NAME = "MI_0600.create_Request";
   private static final String PREPARE_PAYLOAD_OPERATION = "MI_0600.preparePayload";
   private static final String SEND_PENDING_OPERATION = "MI_0600.send_Pending";
   private static final String ZIP_MEDIA_TYPE = "application/zip";
   private static final MediaType INCOMING_ZIP_MEDIA_TYPE = MediaType.parseMediaType(ZIP_MEDIA_TYPE);

   private static final int RET_OK = 0;
   private static final int RET_EXISTS = 4;

   /**
    * Ограничение объёма ZIP при чтении для транспорта.
    */
   private static final int MAX_TRANSPORT_ZIP_BYTES = 128 * 1024 * 1024;
   private static final int CONSISTENCY_WARN_LIMIT  = 100;

   private static final String MARK_SOURCE_SQL = """
         UPDATE xxi.ni_outfiles
            SET rec_state = '1'
          WHERE int_id = ? AND filename = ? AND rec_state = '0'
         """;

   private final XxiRepositoryExecutor db;

   private static String captureSql(TaskContext tc, String key)
   {
      String sql = XXIDsDao.getNativeQuery(tc, Mi0600CaptureSql.class, "Mi0600CaptureSql." + key);
      if (sql == null || sql.isBlank())
         throw new IllegalStateException("MI_0600 SQL not configured: " + key);
      return sql;
   }

   /**
    * Регистрирует один ZIP с несколькими XML в единой транзакции.
    * CAPTURE_PREDICATE задаётся в MI_PRP для конкретного inf_id.
    * Лимиты ограничивают число записей, исходный объём XML и размер ZIP.
    *
    * @return число XML, зарегистрированных и подтверждённых COMMIT
    */
   public int capturePendingXml(
      int infId,
      String predicate,
      int maxFiles,
      long maxXmlBytes,
      int maxZipBytes
   )
   {
      if( infId != 601 && infId != 603 && infId != 611 )
         throw new IllegalArgumentException("MI_0600 invalid initiator infId: " + infId);
      if( predicate == null || predicate.isBlank() )
         return 0; // Нет маршрута: ничего не выбираем.
      if (maxFiles < 1 || maxFiles > 1000)
         throw new IllegalArgumentException("MI_0600 maxFiles must be 1..1000");
      if (maxXmlBytes < 1 || maxZipBytes < 1 || maxZipBytes > MAX_TRANSPORT_ZIP_BYTES)
         throw new IllegalArgumentException("MI_0600 invalid XML/ZIP size limits");

      CaptureReceipt receipt = db.execute(
            "MI_0600.capturePendingXml",
            U.toMap("inf_id", infId, "capture_predicate", predicate, "max_files", maxFiles),
            tc -> {
               try {
                  // TaskContext использует отдельное соединение из пула.
                  // Без этого JDBC выполнял бы каждый запрос с отдельным COMMIT.
                  if( tc.getConnection().getAutoCommit())
                      tc.getConnection().setAutoCommit(false);

                  warnSourceInconsistencies( tc, infId, predicate );

                  CapturedZip zip = buildSourceZip(tc, predicate, maxFiles, maxXmlBytes, maxZipBytes);

                  if (zip.files().isEmpty())
                  {
                     // Завершаем транзакцию без изменений и освобождаем snapshot.
                     tc.rollback();
                     return new CaptureReceipt(0, 0, 0, 0);
                  }

                  String zipName = "xxl_" + infId + "_" + UUID.randomUUID() + ".zip";
                  // Одна сессия и транзакция: вложенный COMMIT запрещён.
                  CreateResult created;
                  try(InputStream zipStream = new ByteArrayInputStream(zip.bytes()))
                  {
                     ParametersByName args = createZipParameters(infId, zipName, zipStream, zip.bytes().length, zip.fileNames(), 1)
                           .toParameters();
                     created = callCreateRequestNoCommit(tc, args, false);
                  }

                  verifyCapturedJournal(tc, infId, created, zipName, zip.bytes().length, zip.fileNames());
                  markSourceRows(tc, zip.files());

                  tc.commit();

                  return new CaptureReceipt(zip.fileNames().size(), created.reqId(), created.itmId(), zip.bytes().length);
               }
               catch (Exception failure) {
                  rollbackWithSuppressed(tc, failure);
                  throw failure;
               }
            }
      );

      if (receipt.fileCount() > 0)
         log.info("MI_0600: пакет XML зарегистрирован: infId={}, reqId={}, itmId={}, " +
               "files={}, zipBytes={}", infId, receipt.reqId(), receipt.itmId(),
               receipt.fileCount(), receipt.zipBytes());

      return receipt.fileCount();
   }

   /**
    * Диагностируем рассинхронизацию без исключений и без исправления данных.
    * Из-за глобальной уникальности имени проверка MI выполняется по filename.
    */
   private void warnSourceInconsistencies(TaskContext tc, int infId, String predicate)
         throws SQLException
   {
      String sql = captureSql(tc, "inconsistencies").formatted(predicate);

      try( PreparedStatement ps = tc.getConnection().prepareStatement(sql) )
      {
         ps.setInt(1, CONSISTENCY_WARN_LIMIT + 1);

         try(ResultSet rs = ps.executeQuery())
         {
            int warned = 0;
            while(rs.next())
            {
               if(++warned > CONSISTENCY_WARN_LIMIT)
               {
                  log.warn("MI_0600: число несогласованных записей превышает {}: inf_id={}", CONSISTENCY_WARN_LIMIT, infId) ;
                  break;
               }
               log.warn("MI_0600: источник REC_STATE=0 уже имеет MI journal: " +
                     "inf_id={}, int_id={}, filename={}",
                     infId, rs.getLong("int_id"), rs.getString("filename"));
            }
         }
      }
   }

   /**
    * Locks source rows and streams their CLOB content into encoding-aware XML ZIP entries.
    * SELECT and CLOB read use one JDBC connection; locks remain held until
    * the caller commits the entire journal + source-state transition.
    */
   private CapturedZip buildSourceZip(TaskContext tc, String predicate, int maxFiles, long maxXmlBytes, int maxZipBytes )
         throws SQLException, IOException
   {
      List<SourceFile> files = new ArrayList<>();
      Set<String>      names = new HashSet<>();

      ByteArrayOutputStream bytes = new ByteArrayOutputStream();

      String sql = captureSql(tc, "selectSource").formatted(predicate);

      try (PreparedStatement ps = tc.getConnection().prepareStatement(sql))
      {
         ps.setInt(1, maxFiles);

         try (ResultSet rs = ps.executeQuery();
              OutputStream zipLimit = new BoundedOutputStream(bytes, maxZipBytes);
              ZipOutputStream zip = new ZipOutputStream(zipLimit, StandardCharsets.UTF_8);
              PreparedStatement fileStmt = tc.getConnection().prepareStatement( captureSql(tc, "fileData")))
         {
            BoundedOutputStream sourceLimit = new BoundedOutputStream(zip, maxXmlBytes);

            while (rs.next())
            {
               long intId = rs.getLong("int_id");
               String filename = rs.getString("filename");
               validateZipEntryName(filename);

               if (!names.add(filename))
                  throw new IOException("Duplicate filename in MI_0600 source batch: " + filename);

               fileStmt.setLong(1, intId);

               try (ResultSet fileRs = fileStmt.executeQuery())
               {
                  if (!fileRs.next())
                     throw new SQLException("NI_OUTFILES.FILEBODY not found: int_id=" + intId);

                  try (Reader body = fileRs.getCharacterStream("file_data"))
                  {
                     if (body == null)
                        throw new IOException("NI_OUTFILES.FILEBODY is NULL: int_id=" + intId);

                     zip.putNextEntry(new ZipEntry(filename));
                     long priorBytes = sourceLimit.written();
                     copyXml(body, sourceLimit);

                     if (sourceLimit.written() == priorBytes)
                        throw new IOException("NI_OUTFILES.FILEBODY is empty: int_id=" + intId);

                     zip.closeEntry();
                     files.add(new SourceFile(intId, filename));
                  }

                  if (fileRs.next())
                     throw new SQLException("NI_OUTFILES source returned multiple bodies: int_id=" + intId);
               }
            }
         }
      }

      return files.isEmpty()
            ? new CapturedZip(new byte[0], List.of())
            : new CapturedZip(bytes.toByteArray(), List.copyOf(files));
   }

   private static final Pattern XML_ENCODING = Pattern.compile(
         "\\bencoding\\s*=\\s*(['\"])([^'\"]+)\\1", Pattern.CASE_INSENSITIVE);

   /**
    * Serializes a CLOB character stream using its XML declaration charset.
    * With no declaration (or no encoding attribute), XML defaults to UTF-8.
    * Only verified encodings are allowed; malformed/unmappable characters
    * cause the enclosing capture transaction to roll back.
    */
   static void copyXml(Reader source, OutputStream target) throws IOException
   {
      PushbackReader reader = new PushbackReader(source, 1024);
      Charset charset = xmlCharset(reader);
      CharsetEncoder encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

      try (Writer writer = new OutputStreamWriter(new NonClosingOutputStream(target), encoder))
      {
         char[] buffer = new char[8192];
         int count;
         while ((count = reader.read(buffer)) != -1)
            writer.write(buffer, 0, count);
      }
   }

   /**
    * Reads only the bounded declaration prefix. Restores every read char.
    * Unsupported declarations are rejected rather than silently transcoded.
    */
   private static Charset xmlCharset(PushbackReader reader) throws IOException
   {
      char[] prefix = new char[1024];
      int count = 0;
      int ch;
      while (count < prefix.length && (ch = reader.read()) != -1)
      {
         prefix[count++] = (char) ch;
         if (ch == '>') break;
      }

      String header = new String(prefix, 0, count);
      boolean bom = header.startsWith("\uFEFF");
      String withoutBom = bom ? header.substring(1) : header;
      Charset charset = StandardCharsets.UTF_8;

      if (withoutBom.startsWith("<?xml")
            && withoutBom.length() > 5
            && Character.isWhitespace(withoutBom.charAt(5)))
      {
         if (!withoutBom.contains("?>"))
            throw new IOException("Unterminated or oversized XML declaration");

         Matcher match = XML_ENCODING.matcher(withoutBom);
         if (match.find())
         {
            String name = match.group(2).trim();
            if ("UTF-8".equalsIgnoreCase(name))
               charset = StandardCharsets.UTF_8;
            else if ("WINDOWS-1251".equalsIgnoreCase(name) || "CP1251".equalsIgnoreCase(name))
               charset = Charset.forName("windows-1251");
            else
               throw new IOException("Unsupported XML declaration encoding: " + name);
         }
      }

      if (bom && !StandardCharsets.UTF_8.equals(charset))
         throw new IOException("XML BOM conflicts with declared encoding: " + charset.name());

      reader.unread(prefix, 0, count);
      return charset;
   }

   private static final class NonClosingOutputStream extends FilterOutputStream
   {
      NonClosingOutputStream(OutputStream out) { super(out); }

      @Override public void close() throws IOException { flush(); }
   }

   private static void validateZipEntryName(String name) throws ZipException
   {
      if (name == null || name.isBlank() || name.length() > 300 ||
            name.equals(".") || name.equals("..") ||
            name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 ||
            name.indexOf('\0') >= 0)
         throw new ZipException("MI_0600 unsafe ZIP filename: " + name);
   }

   /**
    * Verify the journal written by the package before changing the locked
    * business source rows. No COMMIT and no separate connection.
    */
   private static void verifyCapturedJournal(TaskContext tc, int infId,
                                             CreateResult created, String zipName,
                                             int zipBytes, List<String> fileNames)
         throws SQLException
   {
      String sql = """
            SELECT r.inf_id, i.czip_name, i.izip_size,
                   i.izip_files_count, f.czip_file_name
              FROM xxi.mi_req r
              JOIN xxi.mi_0600 i ON i.req_id = r.req_id
              JOIN xxi.mi_0600_f f ON f.itm_id = i.itm_id
             WHERE r.req_id = ? AND i.itm_id = ?
            """;

      Set<String> expected = new HashSet<>(fileNames);
      Set<String> actual = new HashSet<>();
      int count = 0;

      try (PreparedStatement ps = tc.getConnection().prepareStatement(sql))
      {
         ps.setLong(1, created.reqId());
         ps.setLong(2, created.itmId());

         try (ResultSet rs = ps.executeQuery())
         {
            while (rs.next())
            {
               if (rs.getInt("inf_id") != infId
                     || !zipName.equals(rs.getString("czip_name"))
                     || rs.getLong("izip_size") != zipBytes
                     || rs.getInt("izip_files_count") != fileNames.size())
                  throw new SQLException("MI_0600 journal metadata mismatch: req_id="
                        + created.reqId());

               count++;
               actual.add(rs.getString("czip_file_name"));
            }
         }
      }

      if (count != fileNames.size() || !actual.equals(expected))
         throw new SQLException("MI_0600 journal file list mismatch: req_id="
               + created.reqId() + ", expected_count=" + fileNames.size()
               + ", actual_count=" + count);
   }

   /** Меняем статус только тех записей, которые вошли в сохранённый ZIP. */
   private void markSourceRows(TaskContext tc, List<SourceFile> files) throws SQLException
   {
      try(PreparedStatement ps = tc.getConnection().prepareStatement(MARK_SOURCE_SQL))
      {
         for(SourceFile file : files)
         {
            ps.setLong(1, file.intId());
            ps.setString(2, file.filename());
            int updated = ps.executeUpdate();
            if(updated != 1)
               throw new SQLException("MI_0600: обновлено " + updated +
                     " записей NI_OUTFILES для int_id=" + file.intId() +
                     ", filename=" + file.filename() + "; ожидалась одна");
         }
      }
   }

   private static Attrs createZipParameters(
         int infId, String zipName, InputStream zipData, Number zipSize,
         List<String> names, int createType)
   {
      return Attrs.create()
            .put("inf_id", infId)
            .put("zip_name", zipName)
            .putSensitive("zip_data", zipData)
            .put("zip_size", zipSize)
            .put("zip_files_count", names.size())
            .put("file_names", names)
            .put("original_request_uuid", null)
            .put("message_uuid", null)
            .put("ctaxreq_id", null)
            .put("create_type", createType);
   }

   /** Ограничивает число записанных байтов до выделения дополнительной памяти. */
   private static final class BoundedOutputStream extends FilterOutputStream
   {
      private final long maxBytes;
      private long written;

      long written() { return written; }

      BoundedOutputStream(OutputStream delegate, long maxBytes) {
         super(delegate);
         this.maxBytes = maxBytes;
      }

      @Override public void write(int b) throws IOException {
         if (written >= maxBytes)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b);
         written++;
      }

      @Override public void write(byte[] b, int offset, int length) throws IOException {
         Objects.checkFromIndexSize(offset, length, b.length);
         if (length > maxBytes - written)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b, offset, length);
         written += length;
      }
   }

   private static void rollbackWithSuppressed(TaskContext tc, Exception failure)
   {
      try {
         tc.rollback();
      }
      catch (Exception rollbackFailure) {
         failure.addSuppressed(rollbackFailure);
      }
   }

   /**
    * ZIP хранится в БД и передаётся транспорту как byte[] без файлового I/O.
    */
   public PayloadDto preparePayload(long reqId)
   {
      return db.execute( PREPARE_PAYLOAD_OPERATION,
            U.toMap("param_keys", List.of("req_id"), "param_count", 1),
            tc -> {

             try( PreparedStatement ps = tc.getConnection().prepareStatement("select bzip_data from xxi.mi_0600 where req_id = ?") )
               {
                  ps.setLong(1, reqId);

                  try( ResultSet rs = ps.executeQuery() )
                  {
                     if( !rs.next() )
                         throw Errors.payloadBuildFailed("MI_0600 item не найден для request", null, U.toMap("req_id", reqId));

                     byte[] zipData;
                     try (InputStream stream = rs.getBinaryStream("bzip_data"))
                     {
                        if( stream == null)
                            throw Errors.payloadBuildFailed("MI_0600 ZIP payload отсутствует", null, U.toMap("req_id", reqId));
                        zipData = readBinaryLimited(stream, MAX_TRANSPORT_ZIP_BYTES);
                     }

                     if(zipData.length == 0)
                        throw Errors.payloadBuildFailed("MI_0600 ZIP payload пуст", null, U.toMap("req_id", reqId));

                     if(rs.next())
                        throw Errors.payloadBuildFailed("Для MI_0600 request найдено более одного item", null, U.toMap("req_id", reqId));

                     return new PayloadDto(ZIP_MEDIA_TYPE, zipData, zipData.length);
                  }
               }
               catch (IOException failure) {
                  throw Errors.payloadBuildFailed("MI_0600 ZIP payload не удалось прочитать или превышен лимит памяти", failure, U.toMap("req_id", reqId));
               }
               catch (SQLException failure) {
                  throw Errors.dbError(PREPARE_PAYLOAD_OPERATION, failure, U.toMap("req_id", reqId));
               }
            }
         );
   }


   /** */
   private static byte[] readBinaryLimited( InputStream in, int maxBytes ) throws IOException
   {
      final RawBAOS result = new RawBAOS();

      try( OutputStream bounded = new BoundedOutputStream(result, maxBytes) ) {
           in.transferTo(bounded);
      }

      return result.buf();
   }

   /** */
   public Duration getScanDelay()
   {
      return db.execute("getScanDelay", Collections.emptyMap(), tc -> {
         List<Mi0600ScanDelay> rows =
               new SQLDataSet<>(tc, Mi0600ScanDelay.class)
                     .queryAllRows()
                     .execute()
                     .getRows();

         if (rows.size() != 1)
            throw Errors.config(
                  "MI_0600 SCAN_DELAY query must return exactly one row",
                  U.toMap("rows", rows.size())
            );

         Long minutes = rows.get(0).getScanDelay();
         return minutes == null ? Duration.ofMinutes(5) : Duration.ofMinutes(minutes);
      });
   }

   /** */
   public List<InfConfig> loadInfConfigs(InfRole role)
   {
      if( role == null )
          return Collections.emptyList();
      return db.execute("loadInfConfigs", U.toMap("role", role.name()),tc -> new SQLDataSet<>(tc, InfConfig.class).wherePredicat("initiator_cd=" + role.code()).queryAllRows().execute().getRows());
   }

   /** */
   public void sendPending()
   {
      db.execute(SEND_PENDING_OPERATION, Collections.emptyMap(), this::callSendPending);
   }

   /** */
   private Void callSendPending(TaskContext tc) throws Exception
   {
      try {
         try (IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML)
               .name(SEND_PENDING_OPERATION).build().execute()) {
            Integer retCode = call.getReturnValue();
            String retInfo = call.get("ret_info");
            if (retCode == null || retCode != 0)
               throw Errors.xxiCallFailed(SEND_PENDING_OPERATION, 0L,
                     U.nvl(retCode, -1), retInfo, null);
            tc.commit();
            return null;
         }
      }
      catch (Exception failure) {
         rollbackWithSuppressed(tc, failure);
         throw failure;
      }
   }

   /** Сохраняет входящий ZIP и публикует его для бизнес-модуля одной транзакцией. */
   public IncomingResult createIncomingRequest(MiBusinessRequest request)
   {
      var payload = request.payload();
      if (payload == null || payload.size() <= 0)
         throw Errors.miBusinessPayloadBadFormat("MI_0600 ZIP payload is empty", request.dump());
      if (payload.mediaType() == null || !INCOMING_ZIP_MEDIA_TYPE.isCompatibleWith(payload.mediaType()))
         throw Errors.miBusinessPayloadBadFormat("Unsupported MI_0600 payload media type: " + payload.contentType(), request.dump());

      UUID originalRequestUuid = request.originalRequestId();
      UUID messageUuid = request.messageId();
      UUID deliveryKey = originalRequestUuid != null ? originalRequestUuid : messageUuid;
      if (deliveryKey == null)
         throw Errors.miBusinessPayloadBadFormat("MI_0600 request UUID is missing", request.dump());

      int infId = request.infId();
      String zipName = "mi_0600_in_" + infId + "_" + deliveryKey + ".zip";

      return db.execute("MI_0600.createIncomingRequest", request.dump(), tc -> {
         try {
            if (tc.getConnection().getAutoCommit())
               tc.getConnection().setAutoCommit(false);

            CreateResult created;
            try (InputStream zipData = payload.openStream()) {
               ParametersByName args = createZipParameters(infId, zipName, zipData, payload.size(), List.of(), 0)
                     .put("original_request_uuid", originalRequestUuid)
                     .put("message_uuid", messageUuid)
                     .toParameters();

               created = callCreateRequestNoCommit(tc, args, true);
            }
            catch (IOException failure) {
               throw Errors.miBusinessRequestFailed("Не удалось прочитать входящий ZIP MI_0600", failure, request.dump());
            }

            int fileCount;
            if (created.existing()) {
               fileCount = existingArchiveFileCount(tc, created.itmId());
            }
            else {
               // BLOB уже записан в этой транзакции. Читаем имена без повторной загрузки из транспорта.
               IncomingArchive archive = readIncomingArchive(tc, created.itmId(), request);
               publishIncomingArchive(tc, created.itmId(), archive);
               fileCount = archive.fileNames().size();
            }

            tc.commit();
            return new IncomingResult(created.reqId(), created.itmId(), fileCount);
         }
         catch (Exception failure) {
            rollbackWithSuppressed(tc, failure);
            throw failure;
         }
      });
   }

   private static int existingArchiveFileCount(TaskContext tc, long itmId) throws SQLException
   {
      String sql = "SELECT IZIP_FILES_COUNT FROM xxi.MI_0600 WHERE ITM_ID = ?";
      try (PreparedStatement ps = tc.getConnection().prepareStatement(sql)) {
         ps.setLong(1, itmId);
         try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next())
               throw new SQLException("MI_0600 item not found: itm_id=" + itmId);
            return rs.getInt(1);
         }
      }
   }

   private static IncomingArchive readIncomingArchive(TaskContext tc, long itmId, MiBusinessRequest request) throws SQLException
   {
      String length = tc.isPostgreSql() ? "OCTET_LENGTH" : "DBMS_LOB.GETLENGTH";
      String sql = "SELECT " + length + "(BZIP_DATA), BZIP_DATA FROM xxi.MI_0600 WHERE ITM_ID = ?";

      try (PreparedStatement ps = tc.getConnection().prepareStatement(sql)) {
         ps.setLong(1, itmId);
         try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next())
               throw new SQLException("MI_0600 incoming archive not found: itm_id=" + itmId);

            long size = rs.getLong(1);
            if (size <= 0)
               throw Errors.miBusinessPayloadBadFormat("MI_0600 ZIP payload is empty", request.dump());

            try (InputStream source = rs.getBinaryStream(2)) {
               return new IncomingArchive(size, incomingZipFileNames(source));
            }
            catch (ZipException | IllegalArgumentException failure) {
               throw Errors.miBusinessPayloadBadFormat("Некорректный ZIP payload MI_0600", failure, request.dump());
            }
            catch (EOFException failure) {
               throw Errors.miBusinessPayloadBadFormat("Неполный ZIP payload MI_0600", failure, request.dump());
            }
            catch (IOException failure) {
               throw Errors.miBusinessRequestFailed("Не удалось прочитать сохранённый ZIP MI_0600", failure, request.dump());
            }
         }
      }
   }

   private static List<String> incomingZipFileNames(InputStream source) throws IOException
   {
      List<String> names = new ArrayList<>();
      Set<Path> paths = new HashSet<>();

      try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(source))) {
         ZipEntry entry;
         while ((entry = zip.getNextEntry()) != null) {
            String name = entry.getName().replace('\\', '/');
            Path path = Path.of(name).normalize();
            if (name.isBlank() || path.isAbsolute() || name.length() > 1 && name.charAt(1) == ':'
                  || path.startsWith("..") || path.toString().isBlank() || !paths.add(path))
               throw new ZipException("MI_0600 unsafe or duplicate ZIP entry: " + entry.getName());

            if (!entry.isDirectory()) {
               String fileName = path.getFileName().toString().trim();
               validateZipEntryName(fileName);
               names.add(fileName);
            }
            // Читаем содержимое до конца, чтобы проверить размер и CRC записи.
            zip.transferTo(OutputStream.nullOutputStream());
         }
      }

      if (names.isEmpty())
         throw new ZipException("MI_0600 ZIP contains no files");

      return names;
   }

   private static void publishIncomingArchive(TaskContext tc, long itmId, IncomingArchive archive) throws SQLException
   {
      String insertName = "INSERT INTO xxi.MI_0600_F (ITM_ID, CZIP_FILE_NAME) VALUES (?, ?)";
      try (PreparedStatement ps = tc.getConnection().prepareStatement(insertName)) {
         List<String> distinctNames = archive.fileNames().stream().distinct().toList();
         for (String fileName : distinctNames) {
            ps.setLong(1, itmId);
            ps.setString(2, fileName);
            ps.addBatch();
         }

         int[] inserted = ps.executeBatch();
         if (inserted.length != distinctNames.size())
            throw new SQLException("MI_0600 file list was not written completely: itm_id=" + itmId);
         for (int count : inserted) {
            if (count != 1 && count != Statement.SUCCESS_NO_INFO)
               throw new SQLException("MI_0600 could not insert a file name: itm_id=" + itmId);
         }
      }

      String publish = """
            UPDATE xxi.MI_0600
               SET IZIP_SIZE = ?,
                   IZIP_FILES_COUNT = ?,
                   READY_AT = CURRENT_TIMESTAMP
             WHERE ITM_ID = ?
               AND READY_AT IS NULL
               AND TAKEN_AT IS NULL
            """;
      try (PreparedStatement ps = tc.getConnection().prepareStatement(publish)) {
         ps.setLong(1, archive.size());
         ps.setInt(2, archive.fileNames().size());
         ps.setLong(3, itmId);
         if (ps.executeUpdate() != 1)
            throw new SQLException("MI_0600 could not publish an incoming archive: itm_id=" + itmId);
      }
   }

   /**
    * Внутренняя регистрация без COMMIT и ROLLBACK. Транзакцией владеет вызывающий код.
    */
   private CreateResult callCreateRequestNoCommit( TaskContext tc, ParametersByName args, boolean allowExists)
   {
      try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(CREATE_CALL_NAME).callBackParameters(args).build().execute() ) {

         Integer retCode = call.getReturnValue();
         String retInfo = call.get("ret_info");
         Long itmId = call.get("itm_id");
         Long reqId = call.get("req_id");

         boolean accepted = retCode != null && (retCode == RET_OK || (allowExists && retCode == RET_EXISTS));

         if(!accepted)
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, U.nvl(retCode, -1), retInfo, null);

         if( reqId == null )
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, retCode, "out parameter 'req_id' is null", null);

         if( itmId == null )
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, retCode, "out parameter 'itm_id' is null", null);

         return new CreateResult(reqId, itmId, retCode == RET_EXISTS);
      }
   }
}
