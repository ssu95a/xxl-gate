package ru.inversion.edo.xxl.transport;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.inversion.mi.transport.async.IMITransport;
import ru.inversion.mi.transport.async.ITransportRequest;
import ru.inversion.mi.transport.async.TransportContainerRequest;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.utils.converter.TypeConverter;

import java.nio.file.Path;
import java.time.OffsetDateTime;

/**
 * <h5>Default publisher request payload'ов XXL -> MI.</h5>
 * <p>
 * Зона ответственности:
 * - построить envelope;
 * - вызвать MiTransportClient;
 * - преобразовать transport exception в Errors.miPublishFailed(...).
 */
@Component
@RequiredArgsConstructor
public class DefaultMiPublisher implements MiPublisher {

   private static final String BUSINESS_RESPONSE_QUEUE = "mi-edo.responder.responses";

   final private IMITransport miTransport;

   @Override
   public MiPublishReceipt publishAsync( XxlMiEnvelope e )
   {
      boolean messageBuilded = false;

      try {

         final TransportContainerRequest.Builder builder = TransportContainerRequest.builder();

         builder.infNamespace ( e.infNamespace() )
                .requestId    ( e.ids().externalRequestUuid() )
                .originalRequestId
                              ( e.ids().originalRequestUuid() )
                .miCorrelationId
                              ( e.ids().correlationId().toString() )
                .infId        ( e.ids().infId() )
                .xxlVersion   ( e.version() )
                .createdAt    ( e.createdAt().toString() )
                .sourceSystem ( e.source().name() )
                .sourceVersion( e.version() )
                .mimeType     ( MediaType.parseMediaType( e.payload().contentType() ) );

         if( e.payload().data() instanceof Path )
             builder.payload( (Path)e.payload().data() );
         else
             builder.payload( TypeConverter.convert( e.payload().data(), byte[].class ) );

         if( e.kind() == XxlMiEnvelopeKind.MI_BUSINESS_RESPONSE )
             builder.queueName( BUSINESS_RESPONSE_QUEUE );

         ITransportRequest transportRequest = builder.build();

         messageBuilded = true;

         miTransport.sendAsync( transportRequest );

         return new MiPublishReceipt( e.ids().messageId(), null, null, e.ids().correlationId().toString(), OffsetDateTime.now() );

      } catch (Throwable th) {
         Attrs context = Attrs.of("operation", "DefaultMiPublisher.publishAsync")
               .put("phase", messageBuilded ? "publish_to_mi" : "build_transport_message");
         if (e != null && e.ids() != null)
         {
            var ids = e.ids();
            context.putIfNotNull("wsp_id", ids.wspId()).putIfNotNull("inf_id", ids.infId())
                  .putIfNotNull("req_id", ids.reqId()).putIfNotNull("external_uuid", ids.externalRequestUuid())
                  .putIfNotNull("original_request_uuid", ids.originalRequestUuid())
                  .putIfNotNull("message_id", ids.messageId()).putIfNotNull("call_uuid", ids.callUuid())
                  .putIfNotNull("correlation_id", ids.correlationId());
         }
         if (e != null && e.source() != null)
            context.putIfNotNull("source_module", e.source().module());

         if( !messageBuilded  )
             throw Errors.payloadBuildFailed( "Failed build payload container", th, context.toMap() );

         throw Errors.miPublishFailed("Failed to publish request to MI", th, context.toMap());
      }
   }

/*
   private String resolveRequestQueue( XxiCommandContext context )
   {
      String queue = context.inf().getRequestQueue();

      if( queue == null || queue.isBlank() )
      {
         throw Errors.config(
                 "MI request queue is not configured",
                 Errors.mapOf(
                         "req_id", context.requestId(),
                         "inf_id", context.infId(),
                         "wsp_id", context.wspId(),
                         "call_uuid", context.callUuid()
                 )
         );
      }

      return queue;
   }

   private String resolveResponseQueue(XxiCommandContext context) {
      String queue = context.inf().getResponseQueue();

      if (queue == null || queue.isBlank()) {
         return "mi-edo.responses";
      }

      return queue;
   }
*/
}
