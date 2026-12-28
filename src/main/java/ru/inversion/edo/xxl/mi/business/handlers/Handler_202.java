package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequestHandler;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

/** <h5>Соц счет</h5> */
@Component
@RequiredArgsConstructor
public class Handler_202 implements MiBusinessRequestHandler {

   private final Repository_202 repository;
   private final DogPrintService dogPrintService;

   // Повтор одного запроса ждёт текущую обработку в этом экземпляре XXL.
   private final Object[] requestLocks = IntStream.range(0, 64).mapToObj(index -> new Object()).toArray();

   @Override
   public Set<Integer> infIds() {
      return Set.of(202);
   }

   @Override
   public MiBusinessResult handle(MiBusinessRequest request ) {
      UUID originalRequestId = request.requestId();
      if (originalRequestId == null) {
         return repository.apply(request);
      }

      synchronized (requestLocks[Math.floorMod(originalRequestId.hashCode(), requestLocks.length)]) {
         var deposit = repository.findDepositPrint(originalRequestId);
         if (deposit != null) {
            printIfPending(deposit);
            return MiBusinessResult.success(originalRequestId, MiBusinessResult.CODE_SUCCESS,
                  "Заявка на социальный вклад уже обработана",
                  Map.of("req_id", deposit.reqId(), "itm_id", deposit.itemId(), "dog_id", deposit.dogId()), Map.of());
         }

         MiBusinessResult result = repository.apply(request);
         if (result.success()) {
            printIfPending(repository.findDepositPrint(originalRequestId));
         }
         return result;
      }
   }

   private void printIfPending(Repository_202.DepositPrint deposit) {
      if (deposit != null && !deposit.pdfReady()) {
         try (var pdf = dogPrintService.getOrCreate(deposit.itemId())) {
            // Входящий обработчик только обеспечивает сохранение PDF.
         } catch (IOException failure) {
            throw Errors.payloadBuildFailed("Не удалось закрыть поток PDF договора ВС 202", failure,
                  Map.of("inf_id", 202, "req_id", deposit.reqId(), "itm_id", deposit.itemId()));
         }
      }
   }
}
