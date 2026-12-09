package ru.inversion.edo.xxl.xxi.command.mi_0054;

import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.error.XXLException;
import ru.inversion.edo.xxl.mi.Wsp54Namespaces;
import ru.inversion.edo.xxl.transport.MiPublisher;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.transport.XxlMiEnvelope;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.command.XxiCommandContext;
import ru.inversion.edo.xxl.xxi.command.XxiCommandHandler;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;

/** Публикует исходящий сигнал, зарегистрированный Oracle. */
abstract class Wsp54SignalSendHandler extends XxiCommandHandler
{
   private final Wsp54SignalRepository repository;
   private final int infId;
   private final String sourceModule;

   protected Wsp54SignalSendHandler(ReqRepository reqRepository, MiPublisher miPublisher,
                                   Wsp54SignalRepository repository, int infId, String sourceModule)
   {
      super(reqRepository, miPublisher);
      this.repository = repository;
      this.infId = infId;
      this.sourceModule = sourceModule;
   }

   @Override
   public final int wspId()
   {
      return Wsp54Namespaces.WSP_ID;
   }

   @Override
   public final Integer infId()
   {
      return infId;
   }

   @Override
   protected XxlMiEnvelope prepareEnvelope(XxiCommandContext context)
   {
      PayloadDto payload = repository.loadPayload(context.reqId(), infId);

      return XxlMiEnvelope.xxiRequest(context)
            .source(source -> source.module(sourceModule))
            .payload(body -> body.contentType(payload.mediaType())
                  .data(payload.data()).dataSize(payload.dataSize()))
            .build();
   }

   @Override
   protected RuntimeException handleSendException(XxiCommandContext context, Throwable cause, boolean taken, boolean published)
   {
      if (taken && cause instanceof XXLException failure
            && (Errors.ResultCode.MI_PUBLISH_FAILED.equals(failure.getResultCode())
                  || Errors.ResultCode.MI_PUBLISHED_STATUS_UPDATE_FAILED.equals(failure.getResultCode())))
      {
         // Сохраняем BUSY для сверки доставки. ERROR разрешил бы повторную отправку.
         return new XXLException(failure.getNamespace(), failure.getResultCode(), failure.getMessage(), failure,
               failure.getLogPolicy(), Attrs.create(failure.getAttributes())
                     .put("delivery_outcome", published ? "PUBLISHED" : "UNKNOWN")
                     .put("retry_safe", "0").toMap());
      }

      return super.handleSendException(context, cause, taken, published);
   }
}
