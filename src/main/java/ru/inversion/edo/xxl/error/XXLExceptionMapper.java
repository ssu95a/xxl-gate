package ru.inversion.edo.xxl.error;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.utils.U;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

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

      XXLExceptionLogger.log(log, exception, "XXL failure", context);

      Throwable root = causeEx(exception);
      Map<String, Object> diagnostics = ErrorDiagnostics.describe(exception, context);

      Map<String, Object> parameters = new LinkedHashMap<>();
      parameters.put   ( "namespace", exception.getNamespace().name());
      parameters.putAll( exception.getAttributes() );
      parameters.putAll(ErrorDiagnostics.context(diagnostics));
      String resultInfo = ErrorDiagnostics.limit(exception.getMessage(), 300);

      return XXLResponse.fail()
        .resultCode(exception.getResultCode())
        .resultInfo(resultInfo)
        .details(java.util.Objects.equals(resultInfo, exception.getMessage()) ? null : exception.getMessage())
        .causeCode (ErrorDiagnostics.limit(causeCode(exception, root), 100))
        .causeInfo (ErrorDiagnostics.limit(causeInfo(exception, root), 2000))
        .causeDetails(causeDetails(exception, root, diagnostics))
        .parameters(parameters)
      .build();
   }


   /** */
   private String causeCode( XXLException exception, Throwable root ) {
      if( exception.getCause() == null )
          return null;
      return root == null ? null : root.getClass().getSimpleName();
   }


   /** */
   private String causeInfo( XXLException exception, Throwable root ) {
      if( exception.getCause() == null )
          return null;

      return root == null ? null : root.getMessage();
   }


   /** */
   private String causeDetails(XXLException exception, Throwable root, Map<String, Object> diagnostics)
   {
      if( exception.getCause() == null )
          return null;

      return toJsonSafe (
         U.toMap (
            "root_cause_class",   root == null ? null : root.getClass().getName(),
            "root_cause_message", root == null ? null : ErrorDiagnostics.limit(root.getMessage(), 4000),
            "cause_chain",        diagnostics.get("cause_chain")
         )
      );
   }


   /** */
   private Throwable causeEx(Throwable throwable )
   {
      if( throwable == null )
          return null;

      Throwable current = throwable;
      var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());

      while (current.getCause() != null && seen.add(current.getCause())) {
         current = current.getCause();
      }

      return current;
   }


   /** */
   private String shortCause(Throwable throwable) {

      Throwable root = causeEx(throwable);

      if (root == null) {
         return null;
      }

      String message = root.getMessage();

      if( message == null || message.isBlank() )
         return root.getClass().getSimpleName();


      return root.getClass().getSimpleName() + ": " + message;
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
