package ru.inversion.edo.xxl.xxi.command;

import lombok.RequiredArgsConstructor;
import ru.inversion.edo.xxl.xxi.protocol.XXLResponse;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.transport.MiPublishReceipt;
import ru.inversion.edo.xxl.transport.MiPublisher;
import ru.inversion.edo.xxl.transport.XxlMiEnvelope;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;

import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * <h6>Базовый Handler бизнес-направления XXI -> S.</h6>
 * <p>
 * Зона ответственности:
 * Выполняет конкретный workflow по виду сведений / wsp_id/inf_id
 * <ul>
 *  <li>Вызывает take_For_Proc;
 *  <li>Собирает payload;
 *  <li>Выполняет sync или async отправку;
 *  <li>Вызывает to_Sent после фактического старта внешнего маршрута;
 *  <li>Вызывает to_Error при container-level failure после take_For_Proc;
 *  <li>Возвращает SEND_PUBLISHED или SYNC_COMPLETED.
 * </ul>
 * <p>
 * Не принимает входящие ответы из MI.
 */
@RequiredArgsConstructor
public abstract class XxiCommandHandler {

   final private ReqRepository reqRepository;
   final private MiPublisher miPublisher;

   /** */
   abstract public int wspId();

   /**
    * Конкретный вид сведений, обслуживаемый handler'ом.
    * null означает handler по умолчанию для всего WSP.
    */
   public Integer infId()
   {
      return null;
   }

   /** */
   abstract protected XxlMiEnvelope prepareEnvelope( XxiCommandContext context );

   /** */
   public final XXLResponse send(XxiCommandContext context)
   {
      try {
         reqRepository.take4Proc(context.reqId(), getClass().getSimpleName(), context.callUuid());
      } catch (Exception exception) {
         throw handleSendException(context, exception, false, false);
      }
      return sendTaken(context);
   }

   protected final XXLResponse sendTaken(XxiCommandContext context)
   {
      return sendTaken(context, () -> prepareEnvelope(context),
            () -> reqRepository.toSent(context.reqId(), context.callUuid()),
            (failure, published) -> handleSendException(context, failure, true, published));
   }

   /** Публикует готовый конверт после COMMIT и сохраняет итог в той же сессии. */
   protected final XXLResponse sendTaken(TaskContext tc, XxiCommandContext context, XxlMiEnvelope envelope)
   {
      return sendTaken(context, () -> envelope,
            () -> reqRepository.recordPublicationStatus(tc, context.reqId(), context.callUuid(), true),
            (failure, published) -> handleSendException(failure, true, published,
                  () -> reqRepository.recordPublicationStatus(tc, context.reqId(), context.callUuid(), false)));
   }

   private XXLResponse sendTaken(XxiCommandContext context, Supplier<XxlMiEnvelope> envelopeSupplier,
                                 StatusUpdate toSent, BiFunction<Exception, Boolean, RuntimeException> onFailure)
   {
      boolean published = false;
      MiPublishReceipt receipt = null;

      try {
         XxlMiEnvelope envelope = envelopeSupplier.get();

         receipt = Objects.requireNonNull( miPublisher.publishAsync(envelope), "MI publisher returned null receipt" );

         published = true;

         try {
            toSent.apply();
         } catch( Exception e ) {
            throw Errors.miPublishedStatusUpdateFailed (
                 "Контейнер был опубликован в MI, но статус запроса не был изменен на SENT (отправленный)",
                 e,
                 Attrs.merge( context.parameters(), receipt.toMap(), U.toMap( "handler", getClass().getSimpleName(), "published", true, "to_Sent", false ) )
            );
         }

         return XXLResponse.success()
                 .action(context.action())
                 .resultCode("SEND_PUBLISHED")
                 .resultInfo("Контейнер с payload отправлен в MI")
                 .parameters( context.parameters() )
                 .build();

      } catch (Exception exception) {
         throw onFailure.apply(exception, published);
      }
   }

   /**
    * Базовый обработчик Exception - вызывать в блоке catch only
    * @param taken признак, что запрос был взят в обработку, т.е. был вызван take4Proc и удачно завершился
    * */
   protected RuntimeException handleSendException( XxiCommandContext context, Throwable th, boolean taken, boolean published )
   {
      return handleSendException(th, taken, published, () -> reqRepository.toError(context.reqId(), context.callUuid()));
   }

   private static RuntimeException handleSendException(Throwable th, boolean taken, boolean published, StatusUpdate toError)
   {
      if( taken && !published )
      {
         try {
            toError.apply();
         } catch (Throwable toErrorFailure) {
            th.addSuppressed(toErrorFailure);
         }
      }

      if( th instanceof RuntimeException )
          return (RuntimeException)th;

      return new RuntimeException(th);
   }

   @FunctionalInterface
   private interface StatusUpdate
   {
      void apply() throws Exception;
   }
}
