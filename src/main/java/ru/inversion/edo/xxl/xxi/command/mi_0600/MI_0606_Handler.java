package ru.inversion.edo.xxl.xxi.command.mi_0600;

import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.error.XXLException;
import ru.inversion.edo.xxl.transport.MiPublisher;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.transport.XxlMiEnvelope;
import ru.inversion.edo.xxl.xxi.command.XxiCommandContext;
import ru.inversion.edo.xxl.xxi.command.XxiCommandContextFactory;
import ru.inversion.edo.xxl.xxi.command.XxiCommandHandler;
import ru.inversion.edo.xxl.xxi.command.XxiCommandKey;
import ru.inversion.edo.xxl.xxi.command.XxiCommandStatus;
import ru.inversion.edo.xxl.xxi.command.XxiDirectCommandHandler;
import ru.inversion.edo.xxl.xxi.protocol.XXLRequest;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;
import ru.inversion.tc.TaskContext;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ВС 606 SEND_DOCUMENT, XXL -> MI.
 * Объединяет прямой вызов из XXI и автоматическую отправку после 607.
 * Регистрирует документ по OUTFILE_ID. После публикации общий обработчик фиксирует SENT.
 */
@Component
public class MI_0606_Handler extends XxiCommandHandler implements XxiDirectCommandHandler
{
   private static final int WSP_ID = 600;
   private static final int INF_ID = 606;

   private static final XxiCommandKey SEND_DOCUMENT = new XxiCommandKey(INF_ID, "send_document");

   private final MI_0606_Repository repository;
   private final ReqRepository      reqRepository;

   private final XxiCommandContextFactory contextFactory;

   /** Подключает регистрацию 606 в БД, захват запроса и публикацию в MI. */
   public MI_0606_Handler (
      ReqRepository reqRepository,
      MiPublisher miPublisher,
      MI_0606_Repository repository,
      XxiCommandContextFactory contextFactory
   )
   {
      super(reqRepository, miPublisher);
      this.repository     = repository;
      this.reqRepository  = reqRepository;
      this.contextFactory = contextFactory;
   }

   /** Группа WSP 600 в реестре обработчиков XXL. */
   @Override
   public int wspId()
   {
      return WSP_ID;
   }

   /** Выделяет маршрут документа 606 внутри WSP 600. */
   @Override
   public Integer infId() { return INF_ID; }

   /** Регистрирует прямую команду 606 send_document для Multi-Bus. */
   @Override
   public Set<XxiCommandKey> commands()
   {
      return Set.of(SEND_DOCUMENT);
   }

   /** Принимает OUTFILE_ID из команды XXI и запускает 606. */
   @Override
   public XXLResponse handleDirect(XxiCommandKey command, XXLRequest request)
   {
      long outfileId = switch (request.parameters().get("outfile_id")) {
         case Integer id -> id.longValue();
         case Long id -> id;
         case null,
              default -> 0L;
      };

      return sendDocument(outfileId, request);
   }

   /** Регистрирует, захватывает и готовит 606 в транзакции 607. */
   public PreparedDocument prepareDocument(TaskContext tc, long outfileId, UUID callUuid) throws Exception
   {
      XXLRequest command = XXLRequest.builder()
         .action(SEND_DOCUMENT.action())
         .mode("auto")
         .infId(INF_ID)
         .callUuid(callUuid)
      .build();

      validateOutfileId(outfileId, command);
      long reqId = repository.createRequest(tc, outfileId);
      XxiCommandContext context = contextFactory.createForRegisteredRequest(tc, command, reqId);

      if (context.status() != XxiCommandStatus.STATUS_NEW)
         return new PreparedDocument(context, null);

      if (!reqRepository.tryTakeFirst606(tc, reqId, getClass().getSimpleName(), context.callUuid()))
         return new PreparedDocument(contextFactory.createForRegisteredRequest(tc, command, reqId), null);

      return new PreparedDocument(context, prepareEnvelope(context, repository.prepareSendDocument(tc, reqId)));
   }

   /** Публикует готовый 606 после COMMIT и фиксирует статус в той же сессии. */
   public XXLResponse sendPreparedDocument(TaskContext tc, PreparedDocument prepared)
   {
      if (prepared.envelope() == null)
         return alreadyRegistered(prepared.context());

      return withSentStatus(sendTaken(tc, prepared.context(), prepared.envelope()));
   }

   /**
    * Регистрирует 606, захватывает первую попытку и публикует в MI.
    * При неясном результате публикации сохраняет req_id и признак небезопасного повтора в диагностике.
    */
   private XXLResponse sendDocument( long outfileId, XXLRequest request)
   {
      validateOutfileId(outfileId, request);
      long reqId = repository.createRequest(outfileId);

      try {

         XxiCommandContext context = contextFactory.createForRegisteredRequest(request, reqId);

         if( context.status() != XxiCommandStatus.STATUS_NEW )
             return alreadyRegistered(context);

         if (!reqRepository.tryTakeFirst606(reqId, getClass().getSimpleName(), context.callUuid()))
            return alreadyRegistered(contextFactory.createForRegisteredRequest(request, reqId));

         return withSentStatus(sendTaken(context));
      }
      catch (XXLException failure)
      {
         final Map<String, Object> attributes = new LinkedHashMap<>(failure.getAttributes());
         attributes.put("req_id", reqId);
         attributes.put("outfile_id", outfileId);

         if( Errors.ResultCode.MI_PUBLISH_FAILED.equals(failure.getResultCode())
             ||
             Errors.ResultCode.MI_PUBLISHED_STATUS_UPDATE_FAILED.equals(failure.getResultCode())
         )
         {
            attributes.put("delivery_outcome", "UNKNOWN");
            attributes.put("retry_safe", "0");
         }
         throw new XXLException(failure.getNamespace(), failure.getResultCode(), failure.getMessage(),
               failure, failure.getLogPolicy(), attributes);

      }
      catch (RuntimeException failure) {
         throw Errors.internal("Не удалось отправить зарегистрированный документ 606", failure,
               Map.of("req_id", reqId, "outfile_id", outfileId));
      }
   }

   private static void validateOutfileId(long outfileId, XXLRequest request)
   {
      if (outfileId <= 0)
         throw Errors.contract("send_document requires a positive integer outfile_id",
               Map.of("inf_id", INF_ID, "call_uuid", request.getCallUuid()));
   }

   private static XXLResponse withSentStatus(XXLResponse result)
   {
      return XXLResponse.success()
            .action(result.getAction())
            .resultCode(result.getResultCode())
            .resultInfo(result.getResultInfo())
            .parameters(result.getParameters())
            .parameter("status_cd", XxiCommandStatus.STATUS_SENT.value())
            .build();
   }

   /** Возвращает данные зарегистрированного запроса без новой публикации. */
   private static XXLResponse alreadyRegistered(XxiCommandContext context) {
      return XXLResponse.success()
            .action(SEND_DOCUMENT.action())
            .resultCode("ALREADY_REGISTERED")
            .resultInfo("Документ уже зарегистрирован в MI")
            .parameters(context.parameters())
            .build();
   }

   /** Формирует конверт MI с JSON документа 606 из сохранённой копии в БД. */
   @Override
   protected XxlMiEnvelope prepareEnvelope(XxiCommandContext context)
   {
      return prepareEnvelope(context, repository.prepareSendDocument(context.reqId()));
   }

   private static XxlMiEnvelope prepareEnvelope(XxiCommandContext context, PayloadDto payload)
   {
      return XxlMiEnvelope.xxiRequest(context)
              .source (b -> b.module("mi_0606"))
              .payload(b -> b
                      .contentType(payload.mediaType())
                      .data(payload.data())
                      .dataSize(payload.dataSize()))
              .build();
   }

   /** Контекст 606 и готовый конверт. Пустой конверт означает, что повторная отправка не нужна. */
   public record PreparedDocument(XxiCommandContext context, XxlMiEnvelope envelope) {}

}
