package ru.inversion.edo.xxl.mi.business.handlers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequestHandler;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;
import ru.inversion.edo.xxl.util.Attrs;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** ВС 54. Приём сигнала ГИС «Антифрод». */
@Component
@RequiredArgsConstructor
@Slf4j
public class Handler_54 implements MiBusinessRequestHandler
{
   private final Repository_54 repository;
   private final ObjectMapper objectMapper;

   @Override
   public Set<Integer> infIds()
   {
      return Set.of(54);
   }

   @Override
   public MiBusinessResult handle(MiBusinessRequest request)
   {
      Map<String, Object> context = request.dump();

      var payload = request.payload();
      if( payload == null || !MediaType.APPLICATION_JSON.isCompatibleWith(payload.mediaType()) )
          throw Errors.miBusinessPayloadBadFormat("ВС 54 требует payload application/json", context);

      if( request.requestId() == null || request.messageId() == null )
          throw Errors.miBusinessPayloadBadFormat("ВС 54 требует идентификаторы запроса и сообщения MI", context);

      final String signalJson;
      try(InputStream stream = payload.openStream() )
      {
         signalJson = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
      catch (IOException failure)
      {
         throw Errors.miTransportFailed("Не удалось прочитать payload ВС 54 из транспорта", failure,
                      Attrs.create(context).put("phase", "read_payload").put("retry_safe", failure instanceof SocketTimeoutException ? "1" : "0").toMap() );
      }

log.info("JSON:");
log.info(signalJson);


      final JsonNode a;

      try
      {
         a = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(signalJson);
      }
      catch (JsonProcessingException failure) {
         throw Errors.miBusinessPayloadBadFormat("Некорректный JSON сигнала ВС 54", failure, context );
      }

      if( a == null || !a.isArray() || a.size() != 1 )
          throw new IllegalStateException("Ожидался массив ВС 54 из одного элемента");

      JsonNode signal = a.get(0);

       if( signal == null || !signal.isObject() )
           throw Errors.miBusinessPayloadBadFormat("Payload ВС 54 должен быть JSON-объектом", context);

      UUID sigId     = readUuid( signal, "sig_id", context);
      UUID sigTypeId = readUuid( signal, "sigtype_id", context);

      OffsetDateTime sigDt;
      try
      {
         sigDt = OffsetDateTime.parse(signal.path("sig_dt").asText(""));
      }
      catch (DateTimeParseException failure)
      {
         throw Errors.miBusinessPayloadBadFormat("ВС 54: sig_dt должен содержать время ISO 8601 со смещением",
               failure, Attrs.create(context).put("payload_field", "sig_dt").toMap());
      }

      return repository.applySignalReceived( request, sigTypeId, sigId, sigDt, signalJson );
   }

   /** */
   private static UUID readUuid( JsonNode signal, String field, Map<String, Object> context )
   {
      String text = signal.path(field).asText("");

      try
      {
         UUID uuid = UUID.fromString(text);
         if( uuid.toString().equalsIgnoreCase(text) )
             return uuid;
      }
      catch( IllegalArgumentException failure ) {
         throw Errors.miBusinessPayloadBadFormat("ВС 54: " + field + " должен быть UUID", failure, Attrs.create(context).put("payload_field", field).put("uuid_value", text).toMap());
      }

      throw Errors.miBusinessPayloadBadFormat("ВС 54: " + field + " должен быть UUID", Attrs.create(context).put("payload_field", field).put("uuid_value", text).toMap());
   }
}
