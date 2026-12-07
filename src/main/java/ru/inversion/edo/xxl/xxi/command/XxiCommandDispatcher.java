package ru.inversion.edo.xxl.xxi.command;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.xxi.protocol.XXLRequest;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.edo.xxl.error.XXLExceptionMapper;
import ru.inversion.edo.xxl.util.Attrs;

/**
 * <h5>Dispatcher команд XXI -> XXL.</h5>
 * <p>
 * Зона ответственности:
 * - валидирует входной XXLRequest;
 * - создаёт XxiCommandContext;
 * - обрабатывает идемпотентные состояния mi_req;
 * - находит handler по wsp_id;
 * - вызывает handler.send(context);
 * - маппит все Throwable в XXLResponse.
 * Не делает:
 * - take_For_Proc;
 * - to_Sent;
 * - to_Error;
 * - сборку payload;
 * - вызов MI/S;
 * - применение ответов.
 * Эти действия принадлежат конкретному XxiCommandHandler.
 * @see XxiCommandHandler
 */
@Component
@RequiredArgsConstructor
public class XxiCommandDispatcher {

   private final XxiRequestValidator validator;

   private final XxiHandlerRegistry  xxiHandlerRegistry;

   private final XxiCommandContextFactory contextFactory;

   private final XXLExceptionMapper exceptionMapper;

   private final XxiResponseHandler responseHandler;

   public XXLResponse dispatch( XXLRequest request ) {
      Attrs context = Attrs.of("operation", "XxiCommandDispatcher.dispatch").put("phase", "validate_command");

      try {
         if (request != null)
            context.putIfNotNull("request_type", request.getAction())
                  .putIfNotNull("inf_id", request.getInfId())
                  .putIfNotNull("req_id", request.getRequestId())
                  .putIfNotNull("itm_id", request.getItemId())
                  .putIfNotNull("rsp_id", request.getResponseId())
                  .putIfNotNull("external_uuid", request.getExternalUuid())
                  .putIfNotNull("call_uuid", request.getCallUuid())
                  .putIfNotNull("correlation_id", request.getCorrelationId());

         // Проверяем request из XXI, пришел из очереди multi-bus
         validator.validate( request );

         // Формируем пару ВС + команда
         final XxiCommandKey command = new XxiCommandKey( request.getInfId(), request.getAction() );

         // Если не отправка запроса,
         // то идем по другой ветке - direct command
         if( !XxiRequestValidator.ACTION_SEND.equals( command.action() ) )
         {
            context.put("phase", "select_direct_handler");
            XxiDirectCommandHandler handler = xxiHandlerRegistry.getDirectHandler(command);
            context.put("phase", "handle_direct_command").put("handler", handler.getClass().getName());
            return handler.handleDirect( command, request );
         }

         // Если обрабатываем ответ на запрос, то идем в другой flow!
         // Здесь заканчиваем!
         if( "response".equalsIgnoreCase(request.getMessageType()) )
         {
            context.put("phase", "send_response").put("handler", responseHandler.getClass().getName());
            return responseHandler.send(request);
         }

         // Контекст для вызова обработчика запроса из XXI
         context.put("phase", "load_request_context");
         XxiCommandContext commandContext = contextFactory.create( request );
         context.merge(commandContext.parameters()).put("phase", "validate_request_status");

         // Оцениваем данные пришедшие в запросе
         // + состояния реального объекта из БД.
         // Проверка статуса запросов
         XXLResponse response = commandContext.makeResponseOrNull();

         //если статус не подходит для работы, сразу выходим
         if( response != null )
             return response;

         // если есть ошибки, то выходим по Exception
         commandContext.checkSendAllowed( );

         context.put("phase", "select_send_handler");
         final XxiCommandHandler handler = xxiHandlerRegistry.getXxiCommandHandler(commandContext.wspId(), commandContext.infId());

         context.put("phase", "send_request").put("handler", handler.getClass().getName());
         return handler.send(commandContext);

      } catch (Exception e) {
         return exceptionMapper.toXXLResponse(e, context.toMap());
      }
   }
}
