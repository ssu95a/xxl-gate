package ru.inversion.edo.xxl.transport;

/** Имена очередей XXL в транспорте MI. */
public final class MiTransportQueues
{
   public static final String INCOMING_REQUESTS = "${mi-edo.requests:mi-edo.requests}";
   public static final String INCOMING_RESPONSES = "${mi-edo.responses:mi-edo.responses}";
   public static final String OUTGOING_BUSINESS_RESPONSES = "mi-edo.responder.responses";

   private MiTransportQueues() {}
}
