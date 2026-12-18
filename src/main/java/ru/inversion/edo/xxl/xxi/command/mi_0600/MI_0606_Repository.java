package ru.inversion.edo.xxl.xxi.command.mi_0600;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.dataset.ParametersByName;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.S;
import ru.inversion.utils.U;

import java.net.URL;
import java.sql.Blob;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * ВС 606 SEND_DOCUMENT, XXL -> БД -> XXL.
 * Регистрирует файл бизнес-модуля по RSD_OUTFILES.ID. Готовит JSON из сохранённой копии для отправки в MI.
 */
@Repository
@RequiredArgsConstructor
public class MI_0606_Repository
{
   private static final String MEDIA_TYPE = MediaType.APPLICATION_JSON_VALUE;

   private static final URL DEF_XML = MI_0606_Repository.class.getResource("plsql/def.xml");

   private static final String CREATE_REQUEST = "MI_0606.create_Request";
   private static final String PREPARE_SEND_DOCUMENT = "MI_0606.prepare_Send_Document";

   private static final int RET_OK = 0;
   private static final int RET_EXISTS = 4;

   private final XxiRepositoryExecutor db;
   private final ObjectMapper objectMapper;

   /** Фиксирует регистрацию 606 или возвращает существующий REQ_ID при коде 4. */
   public long createRequest(long outfileId)
   {
      return db.execute(CREATE_REQUEST, Map.of("outfile_id", outfileId), tc -> {
         try {
            long reqId = createRequest(tc, outfileId);
            tc.commit();
            return reqId;
         } catch (Exception failure) {
            try {
               tc.rollback();
            } catch (Exception rollbackFailure) {
               failure.addSuppressed(rollbackFailure);
            }
            throw failure;
         }
      });
   }

   /** Регистрирует 606 в транзакции вызывающей стороны. */
   long createRequest(TaskContext tc, long outfileId) throws Exception
   {
      try (IDataCall call = SQLCallBuilder.NEW(tc)
            .url(DEF_XML)
            .name(CREATE_REQUEST)
            .callBackParameters(Attrs.create().put("outfile_id", outfileId).toParameters())
            .build()
            .execute())
      {
         Integer retCode = call.getReturnValue();
         String retInfo = call.get("ret_info");

         if (retCode == null || (retCode != RET_OK && retCode != RET_EXISTS))
            throw Errors.xxiCallFailed(CREATE_REQUEST, 0L, retCode == null ? -1 : retCode,
                  retCode == null ? "out parameter '_return' is null" : retInfo);

         Long reqId = call.get("req_id");
         if (reqId == null || reqId <= 0)
            throw Errors.xxiCallFailed(CREATE_REQUEST, 0L, -1, "out parameter 'req_id' must be positive");
         return reqId;
      }
   }

   /** Собирает JSON SEND_DOCUMENT с docKey и содержимым файла в Base64. */
   public PayloadDto prepareSendDocument(long reqId)
   {
      return buildPayload(reqId, loadSendDocument(reqId));
   }

   PayloadDto prepareSendDocument(TaskContext tc, long reqId) throws Exception
   {
      return buildPayload(reqId, loadSendDocument(tc, reqId));
   }

   private PayloadDto buildPayload(long reqId, SendDocumentData data)
   {
      try
      {
         byte[] payload =
            objectMapper.writeValueAsBytes(
                new SendDocumentPayload(
                  "SEND_DOCUMENT",

                  data.taskId(),
                  data.docKey(),

                  data.docType(),
                  data.errorCode(),

                  data.fileName(),

                  Base64.getEncoder().encodeToString(data.content())
                )
            );

         return new PayloadDto( MEDIA_TYPE, payload, payload.length );

      }
      catch( JsonProcessingException e ) {
         throw Errors.payloadBuildFailed( "Не удалось сформировать SEND_DOCUMENT", e, U.toMap( "req_id", reqId, "task_id", data.taskId(), "doc_key", data.docKey() ) );
      }
   }


   /** Читает сохранённые данные 606 в сессии БД по REQ_ID. */
   private SendDocumentData loadSendDocument(long reqId)
   {
      return db.execute( PREPARE_SEND_DOCUMENT, U.toMap( "req_id", reqId ),tc -> loadSendDocument( tc, reqId ) );
   }


   /** Читает и проверяет OUT процедуры prepare_Send_Document, включая BLOB. */
   private static SendDocumentData loadSendDocument( TaskContext tc, long reqId )
      throws Exception
   {
      ParametersByName args = Attrs.create().put("req_id",reqId).toParameters();

      try (
         IDataCall call =
            SQLCallBuilder
               .NEW(tc)
               .url(DEF_XML)
               .name(PREPARE_SEND_DOCUMENT)
               .callBackParameters(args)
            .build()
               .execute()
      )
      {
         Integer retCode = call.getReturnValue();
         String retInfo  = call.get("ret_info");

         if( retCode == null )
             throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, -1, "out parameter '_return' is null", null );

         // Ошибка prepare_Send_Document означает, что журнал 606 не позволяет восстановить SEND_DOCUMENT.
         if( retCode != RET_OK )
             throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode, retInfo, null );

         String taskId    = call.get("task_id");
         String docKey    = call.get("doc_key");
         String docType   = call.get("doc_type");
         String errorCode = call.get("error_code");
         String fileName  = call.get("file_name");
         Blob fileBody    = call.get("file_body");

         // Некорректные OUT указывают на ошибку исходящего журнала 606.
         if( S.isNullOrEmpty(taskId) )
            throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode, "out parameter 'task_id' is empty", null );

         if( S.isNullOrEmpty(docKey) )
             throw Errors.xxiCallFailed ( PREPARE_SEND_DOCUMENT, reqId,retCode,  "out parameter 'doc_key' is empty", null );

         if( S.isNullOrEmpty(fileName) )
             throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode, "out parameter 'file_name' is empty", null );

         /* SEND_DOCUMENT должен содержать либо docType, либо errorCode. */
         boolean hasDocType   = !S.isNullOrEmpty(docType);
         boolean hasErrorCode = !S.isNullOrEmpty(errorCode);

         if( hasDocType == hasErrorCode )
             throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode,
                   "SEND_DOCUMENT journal must contain exactly one of doc_type/error_code", null );

         if( fileBody == null )
             throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode, "out parameter 'file_body' is null", null );

         final UUID taskUuid;
         final UUID docKeyUuid;

         try
         {
            taskUuid   = UUID.fromString(taskId);
            docKeyUuid = UUID.fromString(docKey);
         }
         catch(IllegalArgumentException e) {
            throw Errors.contract( "SEND_DOCUMENT journal contains invalid UUID", e, Map.of()  );
         }

         byte[] content;

         try
         {
            long length = fileBody.length();

            if( length <= 0)
                throw Errors.xxiCallFailed( PREPARE_SEND_DOCUMENT, reqId, retCode, "out parameter 'file_body' is empty", null );

            // Для Base64 файл читается в byte[]. Math.toIntExact отсекает размер свыше Integer.MAX_VALUE.
            int size = Math.toIntExact(length);
            content = fileBody.getBytes( 1L, size );
         }
         finally
         {
            try {
               fileBody.free();
            }
            catch(Exception ignored)
            { }
         }

         return new SendDocumentData(
            taskUuid,
            docKeyUuid,

            docType,
            errorCode,

            fileName,
            content
         );
      }
   }


   /** Поля и байты документа 606, прочитанные из БД. */
   private record SendDocumentData (

      UUID   taskId,
      UUID   docKey,

      String docType,
      String errorCode,

      String fileName,
      byte[] content
   )
   { }


   /** JSON-контракт SEND_DOCUMENT для MI, docContent содержит Base64. */
   private record SendDocumentPayload(

      String type,

      UUID taskId,
      UUID docKey,

      String docType,
      String errorCode,

      String docFileName,
      String docContent
   )
   { }
}
