package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import ru.inversion.dataset.ParametersByName;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessPayload;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.UUID;

import static ru.inversion.edo.xxl.xxi.command.mi_0600.MI_0600_Repository.callCreateRequestNoCommit;
import static ru.inversion.edo.xxl.xxi.command.mi_0600.MI_0600_Repository.createZipParameters;
import static ru.inversion.edo.xxl.xxi.command.mi_0600.MI_0600_Repository.rollbackWithSuppressed;

/** Публикует входящие архивы MI_0600 в БД для бизнес-модуля. */
@Repository
@RequiredArgsConstructor
public class MI_0600_IncomingRepository
{
   public record IncomingResult(long reqId, long itmId, int fileCount) { }

   private record IncomingArchive(long size, List<String> fileNames) { }

   private static final MediaType ZIP_MEDIA_TYPE = MediaType.parseMediaType("application/zip");
   private static final String RECEIVE_ARCHIVE = "XXI.MI_0600_INBOX_API.RECEIVE_ARCHIVE";
   private static final String RECEIVE_ARCHIVE_SQL = "{call " + RECEIVE_ARCHIVE
         + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)}";

   private final XxiRepositoryExecutor db;

   /** Сохраняет входящий ZIP и публикует его для бизнес-модуля одной транзакцией. */
   public IncomingResult createIncomingRequest(MiBusinessRequest request)
   {
      var payload = request.payload();
      if (payload == null || payload.size() <= 0)
         throw Errors.miBusinessPayloadBadFormat("MI_0600 ZIP payload is empty", request.dump());
      if (payload.mediaType() == null || !ZIP_MEDIA_TYPE.isCompatibleWith(payload.mediaType()))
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

            IncomingResult result = tc.isPostgreSql()
                  ? createPostgresRequest(tc, request, zipName)
                  : receiveOracleArchive(tc, request, zipName);
            tc.commit();
            return result;
         }
         catch (Exception failure) {
            rollbackWithSuppressed(tc, failure);
            throw failure;
         }
      });
   }

   private static IncomingResult receiveOracleArchive(TaskContext tc, MiBusinessRequest request, String zipName)
         throws Exception
   {
      byte[] bytes;
      try (InputStream stream = request.payload().openStream()) {
         bytes = stream.readAllBytes();
      }
      catch (IOException failure) {
         throw Errors.miBusinessRequestFailed("Не удалось прочитать входящий ZIP MI_0600", failure, request.dump());
      }

      List<String> fileNames = readFileNames(bytes, request);
      List<String> distinctNames = fileNames.stream().distinct().toList();

      try (CallableStatement call = tc.getConnection().prepareCall(RECEIVE_ARCHIVE_SQL);
           InputStream zipData = new ByteArrayInputStream(bytes)) {
         Array names = tc.dialect().createArray(tc, "SYS.ODCIVARCHAR2LIST", distinctNames);
         try (AutoCloseable freeNames = names::free) {
            call.setInt(1, request.infId());
            call.setString(2, zipName);
            call.setBlob(3, zipData, bytes.length);
            call.setLong(4, bytes.length);
            call.setInt(5, fileNames.size());
            call.setArray(6, names);
            call.setString(7, uuidText(request.originalRequestId()));
            call.setString(8, uuidText(request.messageId()));
            call.registerOutParameter(9, Types.NUMERIC);
            call.registerOutParameter(10, Types.NUMERIC);
            call.registerOutParameter(11, Types.NUMERIC);
            call.registerOutParameter(12, Types.NUMERIC);
            call.registerOutParameter(13, Types.VARCHAR);
            call.execute();
            return readReceiveResult(call);
         }
      }
   }

   private static String uuidText(UUID uuid)
   {
      return uuid == null ? null : uuid.toString();
   }

   private static IncomingResult readReceiveResult(CallableStatement call) throws SQLException
   {
      int code = call.getInt(12);
      boolean missingCode = call.wasNull();
      String info = call.getString(13);
      long reqId = call.getLong(9);
      if (missingCode || (code != 0 && code != 4))
         throw Errors.xxiCallFailed(RECEIVE_ARCHIVE, reqId, missingCode ? -1 : code, info);

      long itmId = call.getLong(10);
      int savedCount = call.getInt(11);
      if (reqId <= 0 || itmId <= 0 || call.wasNull() || savedCount < 0)
         throw Errors.xxiCallFailed(RECEIVE_ARCHIVE, reqId, code,
               "Invalid RECEIVE_ARCHIVE output: req_id=" + reqId + ", itm_id=" + itmId
                     + ", saved_files_count=" + savedCount + ", ret_info=" + info);

      return new IncomingResult(reqId, itmId, savedCount);
   }

   private static IncomingResult createPostgresRequest(TaskContext tc, MiBusinessRequest request, String zipName)
         throws SQLException
   {
      MiBusinessPayload payload = request.payload();
      MI_0600_Repository.CreateResult created;
      try (InputStream zipData = payload.openStream()) {
         ParametersByName args = createZipParameters(request.infId(), zipName, zipData, payload.size(), List.of(), 0)
               .put("original_request_uuid", request.originalRequestId())
               .put("message_uuid", request.messageId())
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
         IncomingArchive archive = readIncomingArchive(tc, created.itmId(), request);
         publishIncomingArchive(tc, created.itmId(), archive);
         fileCount = archive.fileNames().size();
      }
      return new IncomingResult(created.reqId(), created.itmId(), fileCount);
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
      String sql = "SELECT OCTET_LENGTH(BZIP_DATA), BZIP_DATA FROM xxi.MI_0600 WHERE ITM_ID = ?";

      try (PreparedStatement ps = tc.getConnection().prepareStatement(sql)) {
         ps.setLong(1, itmId);
         try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next())
               throw new SQLException("MI_0600 incoming archive not found: itm_id=" + itmId);

            long size = rs.getLong(1);
            if (size <= 0)
               throw Errors.miBusinessPayloadBadFormat("MI_0600 ZIP payload is empty", request.dump());

            return new IncomingArchive(size, readFileNames(rs.getBytes(2), request));
         }
      }
   }

   private static List<String> readFileNames(byte[] bytes, MiBusinessRequest request)
   {
      try {
         return Mi0600ZipReader.fileNames(bytes);
      }
      catch (IOException | IllegalArgumentException failure) {
         throw Errors.miBusinessPayloadBadFormat("Некорректный ZIP payload MI_0600", failure, request.dump());
      }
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
}
