package ru.inversion.edo.xxl.mi.business.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequestHandler;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;
import ru.inversion.edo.xxl.util.Attrs;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ВС 608 DOCUMENT_STATUS, MI -> XXL -> БД.
 * Передаёт окончательный статус исходящего документа 606 по docKey. taskId для этого маршрута не нужен.
 */
@Component
@RequiredArgsConstructor
public class Handler_608 implements MiBusinessRequestHandler
{
   static final int INF_ID = 608;
   private static final Pattern DOC_KEY = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

   private final Repository_608 repository;
   private final ObjectMapper objectMapper;

   /** Регистрирует отдельный входящий маршрут по ВС 608. */
   @Override
   public Set<Integer> infIds()
   {
      return Set.of(INF_ID);
   }

   /**
    * Пропускает уведомления с notFound или без state.
    * Валидирует форму сообщения и передаёт состояние документа 606 в БД.
    */
   @Override
   public MiBusinessResult handle(MiBusinessRequest request)
   {
      Map<String, Object> context = request.dump();
      JsonNode payload = readPayload(request, context);
      JsonNode notFound = payload.path("notFound");
      JsonNode stateField = payload.path("state");
      if (notFound.booleanValue() || stateField.isMissingNode() || stateField.isNull())
         return MiBusinessResult.success(request.requestId(), MiBusinessResult.CODE_SUCCESS, "DOCUMENT_STATUS пропущен");

      if (!notFound.isBoolean())
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS.notFound должен быть boolean", context);

      String state = stateField.textValue();
      if (state == null)
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS.state должен быть строкой", context);

      String docKey = payload.path("docKey").textValue();
      if (docKey == null || !DOC_KEY.matcher(docKey).matches())
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS.docKey должен быть UUID", context);

      Attrs resultContext = Attrs.of("doc_key", docKey).put("inf_id", INF_ID).put("state", state);
      JsonNode message = payload.path("message");
      if (!message.isMissingNode() && !message.isNull() && !message.isTextual())
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS.message должен быть строкой", Attrs.merge(context, resultContext.toMap()));

      if (request.messageId() == null || request.createdAt() == null)
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS требует UUID и время создания сообщения MI", Attrs.merge(context, resultContext.toMap()));

      Repository_608.ApplyResult result = repository.applyDocumentStatus(request.messageId(), docKey, state,
            message.textValue(), request.createdAt());

      if (!result.accepted())
      {
         String location = ErrorDiagnostics.reportedLocation(result.info());
         if (location == null)
            location = Repository_608.OPERATION;
         String info = result.info();
         if (info == null || info.isBlank())
            info = Repository_608.OPERATION + " завершился с кодом " + result.code();
         return MiBusinessResult.error(request.requestId(), Errors.ResultCode.XXI_CALL_FAILED, info,
               resultContext.put("operation", Repository_608.OPERATION)
                     .put("entity_type", "DOCUMENT").put("entity_id", docKey)
                     .put("error_location", location).put("error_layer", ErrorDiagnostics.oracleLayer(result.info(), location))
                     .putIfNotNull("ret_code", result.code()).putIfNotNull("req_id", result.reqId())
                     .putIfNotNull("itm_id", result.itmId()).toMap());
      }

      return MiBusinessResult.success(request.requestId(), MiBusinessResult.CODE_SUCCESS, "DOCUMENT_STATUS применён",
            Map.of("req_id", result.reqId(), "itm_id", result.itmId()), resultContext.toMap());
   }

   /** Читает JSON-объект DOCUMENT_STATUS и сохраняет причину ошибки разбора. */
   private JsonNode readPayload(MiBusinessRequest request, Map<String, Object> context)
   {
      var payload = request.payload();
      if (payload == null || payload.mediaType() == null || !payload.mediaType().isCompatibleWith(MediaType.APPLICATION_JSON))
         throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS требует payload application/json", context);

      try (InputStream stream = payload.openStream())
      {
         JsonNode status = objectMapper.readTree(stream);
         if (status == null || !status.isObject())
            throw Errors.miBusinessPayloadBadFormat("DOCUMENT_STATUS должен быть JSON-объектом", context);
         return status;
      }
      catch (IOException failure)
      {
         throw Errors.miBusinessPayloadBadFormat("Не удалось разобрать DOCUMENT_STATUS JSON", failure, context);
      }
   }
}
