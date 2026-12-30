package ru.inversion.edo.xxl.xxi.command.response;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.handlers.Mi0202ContractPdfService;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.util.JsonMaps;
import ru.inversion.edo.xxl.xxi.repo.PRsp;
import ru.inversion.utils.U;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

/** ВС 202, D_1 → MI. PDF договора в payload, поля уведомления в headers. */
@Component
@RequiredArgsConstructor
public final class Mi0202ResponsePreprocessor implements XxiResponsePreprocessor
{
   static final int INF_ID = 202;
   private static final String DEPOSIT_OPENED_EVENT = "D_1";

   private final Mi0202ContractPdfService contractPdfService;

   @Override
   public Optional<PreparedResponse> prepare(PRsp response, String payload)
   {
      Map<String, Object> context = U.toMap("inf_id", INF_ID, "req_id", response.getRequestId(),
            "itm_id", response.getItemId(), "rsp_id", response.getResponseId());

      Map<String, Object> notification;
      try {
         notification = JsonMaps.jsonToMap(payload);
      } catch (IllegalArgumentException failure) {
         throw Errors.payloadBuildFailed("Не удалось разобрать JSON уведомления ВС 202", failure, context);
      }

      if (!DEPOSIT_OPENED_EVENT.equals(notification.get("event_code")))
         return Optional.empty();

      try (var contractPdf = contractPdfService.getOrCreate(response.getItemId())) {
         var pdf = PayloadDto.bytea(MediaType.APPLICATION_PDF_VALUE, contractPdf.readAllBytes());
         return Optional.of(new PreparedResponse(pdf, notification));
      } catch (IOException failure) {
         throw Errors.payloadBuildFailed("Не удалось прочитать PDF договора ВС 202", failure, context);
      }
   }
}
