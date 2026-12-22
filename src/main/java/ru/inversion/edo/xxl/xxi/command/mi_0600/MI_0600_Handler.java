package ru.inversion.edo.xxl.xxi.command.mi_0600;

import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.transport.MiPublisher;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.transport.XxlMiEnvelope;
import ru.inversion.edo.xxl.xxi.command.XxiCommandContext;
import ru.inversion.edo.xxl.xxi.command.XxiCommandHandler;
import ru.inversion.edo.xxl.xxi.command.XxiCommandKey;
import ru.inversion.edo.xxl.xxi.command.XxiDirectCommandHandler;
import ru.inversion.edo.xxl.xxi.protocol.XXLRequest;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;
import ru.inversion.mi.transport.sync.MiTransport;
import ru.inversion.mi.transport.sync.contract.ScheduleChangeNotification;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * ВС 601/603/611, БД -> XXL -> MI.
 * Готовит к отправке зарегистрированный ZIP. Прямой вызов 601 уведомляет MI о смене расписания.
 */
@Component
public class MI_0600_Handler extends XxiCommandHandler implements XxiDirectCommandHandler
{
   private static final int WSP_ID = 600;

   private static final String ACTION_SCHEDULE_CHANGE ="schedule_change_notification";

   private static final String RESULT_SCHEDULE_CHANGE_NOTIFIED = "SCHEDULE_CHANGE_NOTIFIED";

   private final MI_0600_Repository repository;

   private final MiTransport transport;


   /** Подключает чтение ZIP из БД и синхронный канал уведомлений MI. */
   public MI_0600_Handler( ReqRepository reqRepository, MiPublisher miPublisher, MI_0600_Repository repository, MiTransport transport )
   {
      super(reqRepository, miPublisher);
      this.repository = repository;
      this.transport  = transport;
   }


   /** Ключ WSP 600 для маршрута отправки из XXI. */
   @Override
   public int wspId()
   {
      return WSP_ID;
   }


   /** Упаковывает ZIP из БД в транспортный конверт MI по REQ_ID. */
   @Override
   protected XxlMiEnvelope prepareEnvelope(XxiCommandContext context)
   {
      final Map<String,Object> headers = new HashMap<>();
      final PayloadDto payload = repository.preparePayload( context.reqId(), headers );

      return
        XxlMiEnvelope.xxiRequest(context)
        .source (b ->b.module("mi_0600") )
        .payload(b ->b.contentType(payload.mediaType()).data(payload.data()).dataSize(payload.dataSize()))
        .headers(h ->h.putAll(headers) )
      .build();
   }

   /** Регистрирует прямую команду 601 schedule_change_notification. */
   @Override
   public Set<XxiCommandKey> commands() {
      return Set.of( new XxiCommandKey(601, ACTION_SCHEDULE_CHANGE) );
   }

   /** Принимает от XXI команду об изменении расписания. */
   @Override
   public XXLResponse handleDirect( XxiCommandKey command, XXLRequest request )
   {
      return switch( command.action() )
      {
         case ACTION_SCHEDULE_CHANGE -> notifyScheduleChanged(request);
         default -> XxiDirectCommandHandler.super.handleDirect(command, request);
      };
   }

   /** Синхронно уведомляет MI и возвращает результат XXI с call_uuid команды. */
   private XXLResponse notifyScheduleChanged(XXLRequest request)
   {
      transport.call( ScheduleChangeNotification.class, null );

      return XXLResponse.success()
              .action(request.getAction())
              .resultCode(RESULT_SCHEDULE_CHANGE_NOTIFIED)
              .resultInfo("MI notified about schedule change")
              .parameter ("call_uuid", request.getCallUuid())
              .build();
   }
}
