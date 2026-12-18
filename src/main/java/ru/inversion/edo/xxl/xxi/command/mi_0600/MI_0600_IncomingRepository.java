package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.error.Errors;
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
import java.sql.Types;
import java.util.List;
import java.util.UUID;

/**
 * ВС 602/604/612, XXL -> БД.
 * Публикует входящие архивы MI_0600 в БД для бизнес-модуля через RECEIVE_ARCHIVE.
 */
@Repository
@RequiredArgsConstructor
public class MI_0600_IncomingRepository
{
   /** Сохранённые в БД REQ_ID, ITM_ID и число файловых записей, в том числе при повторе. */
   public record IncomingResult(long reqId, long itmId, int fileCount) { }

   /** Исходный ZIP, число файловых записей и уникальные имена без каталогов. */
   private record IncomingArchive(byte[] bytes, int fileCount, List<String> fileNames) { }

   private static final MediaType ZIP_MEDIA_TYPE = MediaType.parseMediaType("application/zip");
   private static final String RECEIVE_ARCHIVE = "XXI.MI_0600_INBOX_API.RECEIVE_ARCHIVE";
   private static final String RECEIVE_ARCHIVE_SQL = "{call " + RECEIVE_ARCHIVE
         + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)}";
   private static final String PG_RECEIVE_ARCHIVE = "mi_0600_inbox_api.receive_archive";
   private static final String PG_RECEIVE_ARCHIVE_SQL = "CALL " + PG_RECEIVE_ARCHIVE
         + "(?, ?, ?, ?, ?, ?, ?::uuid, ?::uuid, NULL, NULL, NULL, NULL, NULL)";

   private final XxiRepositoryExecutor db;

   /**
    * Сохраняет входящий ZIP и публикует его для бизнес-модуля одной транзакцией.
    * После COMMIT исходный ZIP доступен исполнительному модулю.
    */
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

      IncomingArchive archive = readArchive(request);
      var diagnostics = request.dump();
      return db.execute("MI_0600.createIncomingRequest", diagnostics, tc -> {
         if (!tc.isOracle() && !tc.isPostgreSql())
            throw Errors.config("Приём архивов MI_0600 поддерживает Oracle и PostgreSQL", diagnostics);

         try {
            if (tc.getConnection().getAutoCommit())
               tc.getConnection().setAutoCommit(false);

            IncomingResult result = tc.isPostgreSql()
                  ? receivePostgresArchive(tc, request, zipName, archive)
                  : receiveOracleArchive(tc, request, zipName, archive);
            tc.commit();
            return result;
         }
         catch (Exception failure) {
            try {
               tc.rollback();
            }
            catch (Exception rollbackFailure) {
               failure.addSuppressed(rollbackFailure);
            }
            throw failure;
         }
      });
   }

   /** Проверяет ZIP до открытия сессии БД. Убирает повторы только из списка имён. */
   private static IncomingArchive readArchive(MiBusinessRequest request)
   {
      byte[] bytes;
      try (InputStream stream = request.payload().openStream()) {
         bytes = stream.readAllBytes();
      }
      catch (IOException failure) {
         throw Errors.miBusinessRequestFailed("Не удалось прочитать входящий ZIP MI_0600", failure, request.dump());
      }

      try {
         List<String> fileNames = Mi0600ZipReader.fileNames(bytes);
         return new IncomingArchive(bytes, fileNames.size(), fileNames.stream().distinct().toList());
      }
      catch (IOException | IllegalArgumentException failure) {
         throw Errors.miBusinessPayloadBadFormat("Некорректный ZIP payload MI_0600", failure, request.dump());
      }
   }

   /** Передаёт исходный ZIP как BLOB вместе с метаданными и UUID доставки. */
   private static IncomingResult receiveOracleArchive(TaskContext tc, MiBusinessRequest request, String zipName,
                                                IncomingArchive archive) throws Exception
   {
      byte[] bytes = archive.bytes();
      try (CallableStatement call = tc.getConnection().prepareCall(RECEIVE_ARCHIVE_SQL);
           InputStream zipData = new ByteArrayInputStream(bytes)) {
         Array names = tc.dialect().createArray(tc, "SYS.ODCIVARCHAR2LIST", archive.fileNames());
         try (AutoCloseable freeNames = names::free) {
            call.setInt(1, request.infId());
            call.setString(2, zipName);
            call.setBlob(3, zipData, bytes.length);
            call.setLong(4, bytes.length);
            call.setInt(5, archive.fileCount());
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

   /** Вызывает PG-процедуру, которая возвращает одну строку со своими OUT-параметрами. */
   private static IncomingResult receivePostgresArchive(TaskContext tc, MiBusinessRequest request, String zipName,
                                                         IncomingArchive archive) throws Exception
   {
      try (PreparedStatement call = tc.getConnection().prepareStatement(PG_RECEIVE_ARCHIVE_SQL)) {
         Array names = tc.getConnection().createArrayOf("varchar", archive.fileNames().toArray(String[]::new));
         try (AutoCloseable freeNames = names::free) {
            call.setInt(1, request.infId());
            call.setString(2, zipName);
            call.setBytes(3, archive.bytes());
            call.setInt(4, archive.bytes().length);
            call.setInt(5, archive.fileCount());
            call.setArray(6, names);
            call.setObject(7, request.originalRequestId());
            call.setObject(8, request.messageId());

            try (ResultSet result = call.executeQuery()) {
               if (!result.next())
                  throw Errors.xxiCallFailed(PG_RECEIVE_ARCHIVE, 0L, -1, "Missing RECEIVE_ARCHIVE output row");

               int code = result.getInt("p_ret_code");
               Integer retCode = result.wasNull() ? null : code;
               int count = result.getInt("p_saved_files_count");
               Integer savedCount = result.wasNull() ? null : count;

               return checkedReceiveResult(
                     PG_RECEIVE_ARCHIVE, retCode, result.getString("p_ret_info"),
                     result.getLong("p_req_id"), result.getLong("p_itm_id"), savedCount
               );
            }
         }
      }
   }

   /** Передаёт UUID в Oracle строкой, сохраняя NULL. */
   private static String uuidText(UUID uuid)
   {
      return uuid == null ? null : uuid.toString();
   }

   /** Разбирает OUT вызова. Код 0 означает новый архив, код 4 возвращает данные исходной записи. */
   private static IncomingResult readReceiveResult(CallableStatement call) throws SQLException
   {
      int code = call.getInt(12);
      Integer retCode = call.wasNull() ? null : code;
      String info = call.getString(13);
      long reqId = call.getLong(9);
      long itmId = call.getLong(10);
      int count = call.getInt(11);
      Integer savedCount = call.wasNull() ? null : count;

      return checkedReceiveResult(RECEIVE_ARCHIVE, retCode, info, reqId, itmId, savedCount);
   }

   private static IncomingResult checkedReceiveResult(String operation, Integer code, String info,
                                                       long reqId, long itmId, Integer savedCount)
   {
      if (code == null || (code != 0 && code != 4))
         throw Errors.xxiCallFailed(operation, reqId, code == null ? -1 : code, info);

      if (reqId <= 0 || itmId <= 0 || savedCount == null || savedCount < 0)
         throw Errors.xxiCallFailed(operation, reqId, code,
               "Invalid RECEIVE_ARCHIVE output: req_id=" + reqId + ", itm_id=" + itmId
                     + ", saved_files_count=" + savedCount + ", ret_info=" + info);

      return new IncomingResult(reqId, itmId, savedCount);
   }
}
