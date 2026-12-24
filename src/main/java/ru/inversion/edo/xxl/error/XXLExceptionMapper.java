package ru.inversion.edo.xxl.error;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.utils.U;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Component
@RequiredArgsConstructor
public class XXLExceptionMapper {

   private final ObjectMapper objectMapper;

   /** */
   static private XXLException normalize( Throwable throwable )
   {
      if( throwable instanceof XXLException exception )
          return exception;

      return Errors.internal (
         "Unexpected XXL error", throwable,
         U.toMap("exception", throwable == null ? null : throwable.getClass().getName() )
      );
   }

   /** */
   public XXLResponse toXXLResponse( Throwable throwable )
   {
      return toXXLResponse(throwable, Map.of());
   }

   public XXLResponse toXXLResponse(Throwable throwable, Map<String, Object> context)
   {
      XXLException exception = normalize( throwable );

      var diagnostics = ErrorDiagnostics.describe(exception, context);
      XXLExceptionLogger.log(log, exception, "XXL failure", diagnostics);
      Throwable root = diagnostics.rootCause();

      Map<String, Object> parameters = new LinkedHashMap<>();
      parameters.put("namespace", exception.getNamespace().name());
      parameters.putAll(exception.getAttributes());
      parameters.putAll(diagnostics.fields());
      String resultInfo = ErrorDiagnostics.limit(exception.getMessage(), 300);

      return XXLResponse.fail()
            .resultCode(exception.getResultCode())
            .resultInfo(resultInfo)
            .details(Objects.equals(resultInfo, exception.getMessage()) ? null : exception.getMessage())
            .causeCode(root == null ? null : ErrorDiagnostics.limit(root.getClass().getSimpleName(), 100))
            .causeInfo(root == null ? null : ErrorDiagnostics.limit(root.getMessage(), 2000))
            .causeDetails(causeDetails(diagnostics))
            .diagnosticParameters(parameters)
            .build();
   }

   private String causeDetails(ErrorDiagnostics.Report diagnostics)
   {
      Throwable root = diagnostics.rootCause();
      if (root == null)
         return null;

      return toJsonSafe(U.toMap(
            "root_cause_class", root.getClass().getName(),
            "root_cause_message", ErrorDiagnostics.limit(root.getMessage(), 4000),
            "cause_chain", diagnostics.causeChain()
      ));
   }

   /** */
   private String toJsonSafe( Map<String, Object> value )
   {
      try {
         return objectMapper.writeValueAsString(value);
      } catch( JsonProcessingException e ) {
         return String.valueOf(value);
      }
   }
}
