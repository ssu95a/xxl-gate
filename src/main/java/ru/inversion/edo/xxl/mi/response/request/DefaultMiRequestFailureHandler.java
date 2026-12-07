package ru.inversion.edo.xxl.mi.response.request;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.mi.response.MiAsyncResponse;
import ru.inversion.edo.xxl.mi.response.ProcessResult;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;
import ru.inversion.utils.S;
import ru.inversion.utils.U;

@Component
@RequiredArgsConstructor
@Slf4j
public class DefaultMiRequestFailureHandler {

   private final ReqRepository reqRepository;

   /** */
   public ProcessResult handle( MiAsyncResponse r )
   {
      String sourceSystem = r.sourceMessage().getSourceSystem();
      var source = Attrs.create(r.parameters())
            .put("error_layer", "MI")
            .put("operation", "receive_request_failure")
            .putIfNotNull("source_system", sourceSystem)
            .put("error_location", S.isNullOrEmpty(sourceSystem) ? "UNKNOWN" : sourceSystem)
            .putIfNotNull("cause_code", r.responseCode())
            .putIfNotNull("cause_info", r.responseInfo())
            .toMap();
      log.warn("MI reported a request failure: diagnostics={}, causeDetails={}",
            ErrorDiagnostics.context(source), ErrorDiagnostics.limit(r.responseDetails(), 4000));

      reqRepository.applyRequestFailure( r.originalRequestId(), r.messageId(), r.kind().name(), r.responseCode(), r.responseInfo(), r.responseDetails(), r.occurredAt() );

      return ProcessResult.success (
         resultCode(r),
         "Request failure applied to XXI",
         Attrs.merge( r.parameters(), U.toMap( "handler", getClass().getSimpleName(), "applied_status", -1 ) )
      );
   }

   /** */
   private String resultCode( MiAsyncResponse response )
   {
      return switch( response.kind() )
      {
         case REQUEST_REJECTED -> "MI_REQUEST_REJECTED_APPLIED";
         case REQUEST_FAILED   -> "MI_REQUEST_FAILED_APPLIED";
         default -> throw new IllegalArgumentException( "Unsupported response kind: " + response.kind() );
      };
   }
}
