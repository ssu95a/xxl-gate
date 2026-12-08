package ru.inversion.edo.xxl.mi.business;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.inversion.mi.transport.async.ReceivedMessage;
import ru.inversion.edo.xxl.error.ErrorDiagnostics;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.error.XXLException;
import ru.inversion.edo.xxl.error.XXLExceptionLogger;
import ru.inversion.edo.xxl.mi.Wsp54Namespaces;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.repo.InfRepository;
import ru.inversion.utils.S;
import ru.inversion.utils.U;

import java.util.*;

/**
 * <h5>Dispatcher бизнес-запросов MI -> XXI. (Мы ответчики)</h5>
 * <p>
 * Зона ответственности:
 * - парсит ReceivedMessage в MiBusinessRequest;
 * - находит business handler;
 * - вызывает XXI API/handler для регистрации или обработки входящего запроса;
 * - формирует MiBusinessResponse;
 * - при бизнес-ошибке формирует error-response, а не просто падает.
 * <p>
 * Не публикует ответ в очередь сам.
 */
@Component
@Slf4j
public final class MiBusinessRequestDispatcher
{
   private final MiBusinessRequestParser parser;
   private final Map<Integer, MiBusinessRequestHandler> handlers;

   final private InfRepository infRepository;

   public MiBusinessRequestDispatcher( MiBusinessRequestParser parser, List<MiBusinessRequestHandler> handlers, InfRepository infRepository )
   {
      this.parser   = parser;
      this.handlers = buildRegistry(handlers);
      this.infRepository = infRepository;
   }

   /** */
   public MiBusinessResult dispatch(ReceivedMessage message )
   {
      MiBusinessRequest request = null;
      String phase = "parse_request";
      String handlerName = null;

      try
      {
         request = parser.parse(message);

         if( request == null )
             throw Errors.miBusinessPayloadBadFormat( "MI business parser returned null", attributes(message, null).toMap() );

         phase = "resolve_inf_id";
         Integer infId = resolveInfId( request.requestType() );

         if( infId == null )
            throw Errors.miBusinessPayloadBadFormat(
              "MI business requestType is empty", attributes(message, request).toMap()
            );

         request = request.withInfId(infId);

         phase = "select_handler";
         MiBusinessRequestHandler handler = handlers.get(infId);

         if( handler == null )
         {
            throw Errors.miBusinessPayloadBadFormat(
                 "Unsupported MI business requestType",
                 attributes(message, request) .put("available_request_types", handlers.keySet()).toMap()
            );
         }

         phase = "handle_request";
         handlerName = handler.getClass().getName();
         MiBusinessResult response = handler.handle(request);

         if( response == null )
         {
            throw Errors.miBusinessCallFailed ( "MI business handler returned null",
                    null,
                    attributes(message, request).put("handler", handler.getClass().getName()).toMap()
            );
         }

         if (response.success())
            return response;

         return MiBusinessResult.error(response.originalRequestId(), response.responseCode(), response.responseInfo(),
               diagnosticContext(message, request, phase, handlerName)
                     .put("error_layer", "XXL")
                     .put("error_location", handlerName + ".handle")
                     .merge(response.attributes()).toMap());
      }
      catch( XXLException exception )
      {
         return errorResponse(message, request, exception, phase, handlerName);
      }
      catch( Exception exception )
      {
         XXLException normalized =
                 Errors.internal(
                         "MI business request dispatch failed",
                         exception,
                         attributes(message, request).toMap()
                 );

         return errorResponse(message, request, normalized, phase, handlerName);
      }
   }

   /** */
   private static Map<Integer, MiBusinessRequestHandler> buildRegistry( List<MiBusinessRequestHandler> source )
   {
      Map<Integer, MiBusinessRequestHandler> result = new LinkedHashMap<>();

      if( source == null || source.isEmpty() )
          return Map.of();

      for( MiBusinessRequestHandler handler : source )
      {
         if( handler == null )
             continue;

         final Set<Integer> infIds = handler.infIds();

         if( infIds == null || infIds.isEmpty() )
         {
            throw Errors.config (
              "MI business handler declares no requestTypes",
              U.toMap( "handler", handler.getClass().getName() )
            );
         }

         for( Integer infId : infIds )
         {
            if( infId == null )
                continue;

            MiBusinessRequestHandler previous = result.putIfAbsent( infId, handler);

            if( previous != null )
               throw Errors.config (
                  "Duplicate MI business requestType", U.toMap( "infId", infId, "handler_1", previous.getClass().getName(), "handler_2", handler.getClass().getName() )
               );
         }
      }

      return Map.copyOf(result);
   }

   /** */
   private static MiBusinessResult errorResponse (
      ReceivedMessage message,
      MiBusinessRequest request,
      XXLException exception,
      String phase,
      String handlerName
   )
   {
      Attrs context = diagnosticContext(message, request, phase, handlerName);
      XXLExceptionLogger.log(log, exception, "MI business request failed", context.toMap());
      return MiBusinessResult.error(
              originalRequestId(message, request),
              exception.getResultCode(),
              exception.getMessage(),
              context
                      .merge(exception.getAttributes())
                      .merge(ErrorDiagnostics.context(ErrorDiagnostics.describe(exception, context.toMap())))
                      .put("namespace", exception.getNamespace().name())
                      .toMap()
      );
   }

   private static Attrs diagnosticContext(ReceivedMessage message, MiBusinessRequest request, String phase, String handlerName)
   {
      return attributes(message, request)
            .put("operation", "MiBusinessRequestDispatcher.dispatch")
            .put("phase", phase)
            .putIfNotNull("handler", handlerName);
   }

   /** */
   private static UUID originalRequestId(
     ReceivedMessage message,
     MiBusinessRequest request
   )
   {
      if( request != null && request.messageId() != null )
         return request.messageId();

      if( message != null )
         return message.getRequestId();

      return null;
   }

   /** */
   private static Attrs attributes( ReceivedMessage message, MiBusinessRequest request )
   {
      Attrs result = Attrs.create();

      if( message != null )
      {
         result
           .putIfNotNull("request_id", message.getRequestId())
           .putIfNotNull("original_request_id", message.getOriginalRequestId())
           .putIfNotNull("mi_correlation_id", message.getMiCorrelationId())
           .putIfNotNull("inf_id", message.getInfId())
           .putIfNotNull("inf_namespace", message.getInfNamespace())
           .putIfNotNull("source_system", message.getSourceSystem())
           .putIfNotNull("source_version", message.getSourceVersion())
           .putIfNotNull("created_at", message.getCreatedAt())
           .putIfNotNull("occurred_at", message.getOccurredAt())
           .putIfNotNull("delivery_tag", message.getDeliveryTag());
      }

      if( request != null )
      {
         result
           .putIfNotNull("business_message_id", request.messageId())
           .putIfNotNull("inf_id", request.infId())
           .putIfNotNull("request_type", request.requestType())
           .putIfNotNull("business_created_at", request.createdAt());
      }

      return result;
   }

   /** */
   private Integer resolveInfId( String ns )
   {
      if( S.isNullOrEmpty(ns) )
          return null;

      ns = ns.trim().toLowerCase(Locale.ROOT);

      if (Wsp54Namespaces.RECEIVE_SIGNAL.equals(ns))
         return Wsp54Namespaces.RECEIVE_SIGNAL_INF_ID;

      return infRepository.findInfIdByNamespace(ns);

   }
}
