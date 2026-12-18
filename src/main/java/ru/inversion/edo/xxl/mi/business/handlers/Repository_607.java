package ru.inversion.edo.xxl.mi.business.handlers;

import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.dataset.ParametersByName;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.S;
import ru.inversion.utils.U;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;


/**
 * ВС 607 DOCUMENT_RECEIVED, XXL -> БД.
 * Один вызов MI_0607_Api.process_Document_Received ведёт журнал MI_REQ/MI_0600/MI_0600_F
 * и обрабатывает RSD_BASES через RD_PKG.CreateBase и RD_PKG.Parsing.
 * Вызывающая сторона управляет сессией и транзакцией 607 и связанного 606.
 */
@Repository
public class Repository_607
{
   private static final URL DEF_XML = Repository_607.class.getResource("/ru/inversion/edo/xxl/xxi/command/mi_0600/plsql/def.xml");

   static final String PROCESS_DOCUMENT_RECEIVED = "MI_0607.process_Document_Received";

   static final String DUPLICATE_REQUEST = "MI_0607_DUPLICATE_REQUEST";
   static final String INVALID_DOC_TYPE = "MI_0607_INVALID_DOC_TYPE";

   private static final int RET_FAIL               = -1;
   private static final int RET_OK                 = 0;

   private static final int RET_CREATE_BASE_FAILED = 1;
   private static final int RET_DOC_TYPE_MISMATCH  = 2;
   private static final int RET_PARSING_FAILED     = 3;

   /** Передаёт документ 607 в БД в транзакции вызывающей стороны. */
   public ReceiveResult processDocumentReceived (
      TaskContext tc,
      int infId,

      UUID originalRequestUuid,
      UUID messageUuid,
      UUID correlationId,

      UUID taskId,
      String docType,
      OffsetDateTime docDate,

      String fileName,
      byte[] fileBody
   ) throws Exception
   {
      if (!tc.isOracle())
         throw Errors.config("Обработка DOCUMENT_RECEIVED требует Oracle для вызова " + PROCESS_DOCUMENT_RECEIVED,
               Map.of("inf_id", infId, "original_request_uuid", originalRequestUuid));

      // Для Oracle DATE передаём время в UTC через JDBC Timestamp.
      Timestamp documentDate = Timestamp.valueOf(docDate.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
      try( InputStream body = new ByteArrayInputStream(fileBody) )
      {
         Attrs attrs = Attrs.create()
            .put("inf_id", infId)
            .put("original_request_uuid", originalRequestUuid.toString())
            .put("message_uuid", messageUuid.toString())
            .put("correlation_id", correlationId == null ? null : correlationId.toString())
            .put("task_id", taskId.toString())
            .put("doc_type", docType)
            .put("doc_date", documentDate)
            .put("file_name", fileName)
            .putSensitive("file_body", body);

         ParametersByName args = attrs.toParameters();
         try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(PROCESS_DOCUMENT_RECEIVED)
               .callBackParameters(args).build().execute() )
         {
            return readResult(call);
         }
      }
   }

   /** Проверяет OUT процедуры 607. При успехе читает OUTFILE_ID для автоматического 606. */
   private static ReceiveResult readResult(IDataCall call)
   {
      Integer retCode = call.getReturnValue();
      if( retCode == null )
          throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, 0L, RET_FAIL, "out parameter '_return' is null", null );

      String retInfo = call.get("ret_info");
      if( isDuplicateRequest(retCode, retInfo) )
          return new ReceiveResult( retCode, retInfo, null, null, null, null, null, null );

      if( !isKnownResultCode(retCode))
          throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, 0L, retCode, "MI_0607_Api returned unsupported ret_code", null );


      Long reqId       = call.get("req_id");
      Long itmId       = call.get("itm_id");
      Long baseId      = call.get("base_id");

      String fileType  = call.get("file_type");
      Long parseResult = call.get("parse_result");

      // Новый журнал имеет идентификаторы и при отрицательном результате.
      if( reqId == null || itmId == null )
          throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, 0L, retCode, "out parameter 'req_id' or 'itm_id' is null", null );

      Long outfileId = null;
      // Выходные данные RSD обязательны при успешном разборе.
      if( retCode == RET_OK )
      {
         if( baseId == null )
             throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, reqId, retCode, "out parameter 'base_id' is null", null );

         if( S.isNullOrEmpty(fileType) )
             throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, reqId, retCode, "out parameter 'file_type' is null", null );

         if( parseResult == null )
             throw Errors.xxiCallFailed( PROCESS_DOCUMENT_RECEIVED, reqId, retCode, "out parameter 'parse_result' is null", null );

         outfileId = call.get("outfile_id");
      }

      return new ReceiveResult(retCode, retInfo, reqId, itmId, baseId, fileType, parseResult, outfileId);
   }

   /** Распознаёт отказ повторного requestId по коду и префиксу Oracle. */
   private static boolean isDuplicateRequest(int retCode, String retInfo)
   {
      return retCode == RET_FAIL && retInfo != null && retInfo.startsWith(DUPLICATE_REQUEST + ":");
   }

   /** Допускает успех и штатные бизнес-отказы с журналом MI. */
   private static boolean isKnownResultCode(int retCode)
   {
      return switch(retCode)
      {
         case RET_OK,
              RET_CREATE_BASE_FAILED,
              RET_DOC_TYPE_MISMATCH,
              RET_PARSING_FAILED -> true;

         default -> false;
      };
   }


   /** Проверяет входной JDBC-контракт 607. */
   static void validate (
      UUID originalRequestUuid,
      UUID messageUuid,

      UUID taskId,
      String docType,
      OffsetDateTime docDate,

      String fileName,
      byte[] fileBody
   )
   {
      if( originalRequestUuid == null )
          throw Errors.contract( "DOCUMENT_RECEIVED.originalRequestId отсутствует" );

      if( messageUuid == null )
          throw Errors.contract( "DOCUMENT_RECEIVED messageUuid отсутствует" );

      if( taskId == null )
          throw Errors.contract( "DOCUMENT_RECEIVED.taskId отсутствует" );

      if( S.isNullOrEmpty(docType) )
          throw Errors.contract( "DOCUMENT_RECEIVED.docType отсутствует" );

      if( docDate == null)
          throw Errors.contract( "DOCUMENT_RECEIVED.docDate отсутствует" );

      if(S.isNullOrEmpty(fileName))
         throw Errors.contract( "DOCUMENT_RECEIVED.fileName отсутствует" );

      if( fileName.length() > 100 )
      {
         throw Errors.contract(
            "DOCUMENT_RECEIVED.fileName превышает VARCHAR2(100)",
            U.toMap( "file_name", fileName, "length", fileName.length() )
         );
      }

      if( fileBody == null || fileBody.length == 0 )
          throw Errors.contract( "DOCUMENT_RECEIVED.file пуст" );
   }


   /**
    * Результат MI_0607_Api.process_Document_Received.
    * parseResult относится к RD_PKG.Parsing. outfileId указывает файл для 606.
    */
   public record ReceiveResult(
           int retCode,
           String retInfo,

           Long reqId,
           Long itmId,

           Long baseId,
           String fileType,
           Long parseResult,
           Long outfileId
   )
   {
      /** Документ успешно обработан. */
      public boolean success()
      {
         return retCode == RET_OK;
      }

      /** Повтор бизнесового requestId входящего документа. */
      public boolean duplicate()
      {
         return isDuplicateRequest(retCode, retInfo);
      }
   }
}
