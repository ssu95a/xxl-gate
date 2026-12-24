package ru.inversion.edo.xxl.mi.response;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.inversion.mi.transport.async.ReceivedMessage;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.error.XXLException;
import ru.inversion.edo.xxl.error.XXLExceptionLogger;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.utils.U;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <h5>Dispatcher async-ответов MI -> XXL -> XXI</h5>
 * <p>
 * <p>Зона ответственности:</p>
 * <ul>
 *    <li>Распарсить ReceivedMessage в MiAsyncResponse;</li>
 *    <li>Выбрать подходящий MiAsyncResponseHandler;</li>
 *    <li>Вызвать handler.handle(response);</li>
 *    <li>Преобразовать исключение в ProcessResult.</li>
 * </ul>
 * <p>
 * <p>Не выполняет:</p>
 * <ul>
 *    <li>Чтение из очереди;</li>
 *    <li>Проверку доступности XXI;</li>
 *    <li>Анализ SQLException и SQLState;</li>
 *    <li>Publish ответов в MI.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MiAsyncResponseDispatcher {

   private final MiAsyncResponseParser parser;
   private final List<MiAsyncResponseHandler> handlers;

   public ProcessResult dispatch(ReceivedMessage message)
   {
      Attrs context = Attrs.create()
            .put("operation", "MiAsyncResponseDispatcher.dispatch")
            .put("phase", "parse_response");
      try {
         context.merge(MiAsyncResponse.messageParameters(message));

         MiAsyncResponse response = parser.parse(message);
         context.merge(response.parameters()).put("phase", "select_handler");

         log.info (
                 "MI async response parsed: kind={}, infId={}, originalRequestId={}, itemCount={}, errorCount={}",
                 response.kind(),
                 response.infId(),
                 response.originalRequestId(),
                 response.itemCount(),
                 response.errors().size()
         );

         MiAsyncResponseHandler handler = findHandler(response);
         context.put("handler", handler.getClass().getName()).put("phase", "handle_response");

         log.info ( "MI async response handler selected: handler={}, kind={}, infId={}", handler.getClass().getSimpleName(), response.kind(), response.infId() );

         ProcessResult result = handler.handle(response);

         log.info(
                 "MI async response dispatched: success={}, retry={}, resultCode={}",
                 result.success(),
                 result.shouldRetry(),
                 result.resultCode()
         );

         return result;

      } catch (Exception exception) {
         return toProcessResult(exception, context.toMap());
      }
   }


   /** */
   private MiAsyncResponseHandler findHandler( MiAsyncResponse response )
   {
      for( MiAsyncResponseHandler handler : handlers )
      {
         if( handler.supports(response) )
             return handler;
      }

      throw Errors.miResponseBadFormat( "MiAsyncResponseHandler not found", response.parameters() );
   }


   /** */
   private ProcessResult toProcessResult( Exception failure, Map<String, Object> context )
   {
      XXLException exception = normalize(failure);

      var diagnostics = ErrorDiagnostics.describe(exception, context);
      XXLExceptionLogger.log(log, exception, "MI async response failure", diagnostics);

      Map<String, Object> parameters = new LinkedHashMap<>(context);

      parameters.put( "namespace", exception.getNamespace().name() );

      parameters.putAll(exception.getAttributes());
      parameters.putAll(diagnostics.fields());

      if( shouldRetry(exception) )
          return ProcessResult.retryable( exception.getResultCode(), exception.getMessage(), parameters );

      return ProcessResult.terminal( exception.getResultCode(), exception.getMessage(), parameters );
   }


   /** */
   private XXLException normalize ( Throwable throwable )
   {
      if( throwable instanceof XXLException exception )
          return exception;

      return Errors.internal (
         "Unexpected async response processing error",
         throwable, U.toMap( "exception", throwable == null ? null : throwable.getClass().getName())
      );
   }


   /**
    * Повторить ли сообщение!
    * <p>
    * Работает только для ошибок инфраструктуры БД.
    */
   private boolean shouldRetry( XXLException exception )
   {
      return switch( exception.getResultCode() ) {
         case Errors.ResultCode.TECHNICAL_BREAK,
              Errors.ResultCode.DB_ERROR -> true;
         default -> false;
      };
   }


}
