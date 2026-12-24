package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.command.XxiCommandStatus;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;

import java.net.URL;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/**
 * ВС 608 DOCUMENT_STATUS, XXL -> БД. Вызывает MI_0606_Api.apply_Document_Status.
 * Oracle по docKey завершает 606 и меняет RSD_OUTFILES.REC_STATE на 3 при PROCESSED или A при ошибке.
 */
@Repository
@RequiredArgsConstructor
public class Repository_608
{
   static final String OPERATION = "MI_0606_Api.apply_Document_Status";
   private static final String APPLY_DOCUMENT_STATUS = "MI_0608.apply_Document_Status";
   private static final String UNSUPPORTED_DOCUMENT_STATE = "MI_0606_UNSUPPORTED_DOCUMENT_STATE";
   private static final URL DEF_XML = Repository_608.class.getResource("plsql/def.xml");
   private static final DateTimeFormatter ORACLE_RESPONSE_TIME =
         DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS xxx", Locale.ROOT);
   private static final int RET_OK = 0;
   private static final int RET_BAD_STATE = 2;
   private static final int RET_ALREADY_APPLIED = 5;

   private final XxiRepositoryExecutor db;
   private final ReqRepository reqRepository;

   /**
    * Передаёт статус 608 в Oracle и фиксирует новый результат.
    * Если 606 ещё переходит в SENT, допускает повтор обработки статуса.
    */
   public ApplyResult applyDocumentStatus(UUID messageId, String docKey, String state, String message, OffsetDateTime responseTime)
   {
      Attrs parameters = Attrs.of("inf_id", Handler_608.INF_ID)
            .put("message_uuid", messageId.toString()).put("doc_key", docKey).put("state", state)
            .put("response_time", ORACLE_RESPONSE_TIME.format(responseTime)).putSensitive("message", message);
      var diagnostics = Attrs.create(parameters.toSafeMap())
            .put("entity_type", "DOCUMENT").put("entity_id", docKey).toMap();

      ApplyResult applied = db.execute(OPERATION, diagnostics, tc -> {
         if (!tc.isOracle())
            throw Errors.config("DOCUMENT_STATUS требует Oracle для вызова " + OPERATION, diagnostics);

         try
         {
            if (tc.getConnection().getAutoCommit())
               tc.getConnection().setAutoCommit(false);

            ApplyResult result;
            try (IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(APPLY_DOCUMENT_STATUS)
                  .callBackParameters(parameters.toParameters()).build())
            {
               call.execute();
               result = new ApplyResult(call.getReturnValue(), call.get("ret_info"), call.get("req_id"), call.get("itm_id"));
            }

            if (result.accepted() && (result.reqId() == null || result.itmId() == null))
               throw Errors.xxiCallFailed(OPERATION, 0L, result.code(), "DOCUMENT_STATUS: отсутствует req_id или itm_id");

            if (Integer.valueOf(RET_OK).equals(result.code()))
               tc.commit();
            else
               tc.rollback();
            return result;
         }
         catch (Exception failure)
         {
            try {
               tc.rollback();
            }
            catch (Exception rollbackFailure) {
               failure.addSuppressed(rollbackFailure);
               throw failure;
            }
            if (ErrorDiagnostics.hasDatabaseApplicationCode(failure, UNSUPPORTED_DOCUMENT_STATE))
               throw Errors.miBusinessPayloadBadFormat("Недопустимый DOCUMENT_STATUS.state", failure,
                     Attrs.create(diagnostics).put("payload_field", "state")
                           .put("error_code", UNSUPPORTED_DOCUMENT_STATE).toMap());
            throw failure;
         }
      });

      if (Integer.valueOf(RET_BAD_STATE).equals(applied.code()) && applied.reqId() != null)
      {
         // Статус может прийти до коммита перехода исходящего запроса в SENT.
         var status = XxiCommandStatus.of(reqRepository.getRequest(applied.reqId()).getStatus());
         if (status == XxiCommandStatus.STATUS_IN_WORK || status == XxiCommandStatus.STATUS_SENT)
            throw Errors.technicalBreak("Повторить DOCUMENT_STATUS после перехода SEND_DOCUMENT в SENT", null,
                  Attrs.create(diagnostics).put("req_id", applied.reqId()).put("ret_code", applied.code())
                        .putIfNotNull("ret_info", applied.info()).toMap());
      }

      return applied;
   }

   /** Код, диагностика и идентификаторы исходящего запроса 606. */
   public record ApplyResult(Integer code, String info, Long reqId, Long itmId)
   {
      /** Считает успешными новое применение и повтор того же сообщения. */
      boolean accepted()
      {
         return Integer.valueOf(RET_OK).equals(code) || Integer.valueOf(RET_ALREADY_APPLIED).equals(code);
      }
   }
}
