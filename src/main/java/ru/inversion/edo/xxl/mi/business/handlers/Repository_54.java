package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.Wsp54Namespaces;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;

import java.net.URL;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class Repository_54
{
   private static final URL DEF_XML = Repository_54.class.getResource("plsql/def.xml");

   private static final String OPERATION         = "MI_0054_Api.apply_Signal_Received";
   private static final String CALL              = "MI_0054.apply_Signal_Received";
   private static final String DUPLICATE_REQUEST = "MI_0054_DUPLICATE_REQUEST";

   private static final DateTimeFormatter ORACLE_SIGNAL_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSSSS xxx", Locale.ROOT);

   private final XxiRepositoryExecutor db;

   /** */
   public MiBusinessResult applySignalReceived( MiBusinessRequest request, UUID sigTypeId, UUID sigId, OffsetDateTime sigDt, String signalJson )
   {
      Attrs context =
         Attrs.of("inf_id", Wsp54Namespaces.RECEIVE_SIGNAL_INF_ID )
             .put( "original_request_uuid", request.requestId().toString() )
             .put( "message_uuid", request.messageId().toString() )
             .put( "correlation_id", request.correlationId() == null ? null : request.correlationId().toString() )
             .put( "sig_type_id", sigTypeId.toString()).put("sig_id", sigId.toString() )
             .put( "sig_dt", ORACLE_SIGNAL_TIME.format(sigDt) )
             .put( "entity_type", "SIGNAL" )
             .put( "entity_id", sigId.toString() );

      Attrs parameters = Attrs.create( context.toMap() ).putSensitive(" sig_payload", signalJson );

      return db.execute(OPERATION, context.toMap(), tc -> {

         if(!tc.isOracle() )
             throw Errors.config("Приём сигнала ВС 54 требует Oracle для вызова " + OPERATION, context.toMap());

         try
         {
            if( tc.getConnection().getAutoCommit() )
                tc.getConnection().setAutoCommit(false);

            Integer code;
            String info;
            Long reqId;
            Long itmId;

            try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(CALL).callBackParameters(parameters.toParameters()).build() )
            {
               call.execute();

               code  = call.getReturnValue();
               info  = call.get("ret_info");
               reqId = call.get("req_id");
               itmId = call.get("itm_id");
            }

            context.put( "operation", OPERATION )
                   .putIfNotNull("ret_code", code)
                   .putIfNotNull("req_id", reqId )
                   .putIfNotNull("itm_id", itmId );

            if( Integer.valueOf(-1).equals(code) && reqId == null && itmId == null && info != null && info.startsWith( DUPLICATE_REQUEST + ":"))
            {
               tc.rollback();
               return MiBusinessResult.error( request.requestId(), DUPLICATE_REQUEST, info, context.toMap() );
            }

            if( code == null || (code != 0 && code != -1) || reqId == null || itmId == null )
                throw Errors.xxiCallFailed(OPERATION, reqId == null ? 0L : reqId, code == null ? -1 : code, "Неожиданный результат приёма ВС 54: " + info);

            MiBusinessResult result;

            if( code == 0 )
                result = MiBusinessResult.success(request.requestId(), MiBusinessResult.CODE_SUCCESS, info, Map.of("req_id", reqId, "itm_id", itmId), context.toMap() );
            else
            {
               String location = ErrorDiagnostics.reportedLocation(info);
               if( location == null )
                   location = OPERATION;

               result = MiBusinessResult.error (
                  request.requestId(),
                  Errors.ResultCode.XXI_CALL_FAILED,
                  info,
                  context.put("error_location", location).put("error_layer", ErrorDiagnostics.oracleLayer(info, location)).toMap()
               );
            }

            // При штатном отказе Oracle уже откатил бизнес-изменения и сохранил результат в журнале.
            tc.commit();
            return result;
         }
         catch (Exception failure)
         {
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
}
