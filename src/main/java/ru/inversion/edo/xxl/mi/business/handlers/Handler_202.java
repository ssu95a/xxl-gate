package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequestHandler;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;

import java.util.Map;
import java.util.Set;

/** <h5>Соц счет</h5> */
@Component
@RequiredArgsConstructor
public class Handler_202 implements MiBusinessRequestHandler {

   private static final Set<String> BUSINESS_REJECTIONS = Set.of(
         "MI_0202_CLIENT_NOT_FOUND", "MI_0202_DICT_CHECK_REJECTED");

   private final Repository_202 repository;

   @Override
   public Set<Integer> infIds() {
      return Set.of(202);
   }

   @Override
   public MiBusinessResult handle(MiBusinessRequest request ) {
      var requestId = request.requestId();
      if (requestId == null) {
         return repository.apply(request);
      }

      var sent = repository.findSentResponse(requestId);
      if (sent != null) {
         return MiBusinessResult.success(requestId, MiBusinessResult.CODE_SUCCESS,
               "Ответ ВС 202 уже опубликован, rsp_id=" + sent.rspId());
      }

      var result = repository.apply(request);
      String rejectionCode = businessRejectionCode(result);
      if (rejectionCode == null) {
         return result;
      }

      sent = repository.findSentResponse(requestId);
      if (sent == null) {
         return result;
      }

      return MiBusinessResult.businessRejected(requestId, rejectionCode,
            "Отказ ВС 202 опубликован, result_code=" + sent.resultCode(),
            Map.of("inf_id", 202, "req_id", sent.reqId(), "itm_id", sent.itemId(),
                  "rsp_id", sent.rspId(), "error_layer", "XXI"));
   }

   private static String businessRejectionCode(MiBusinessResult result)
   {
      String info = result.responseInfo();
      if (!"-1".equals(result.responseCode()) || info == null) {
         return null;
      }

      int separator = info.indexOf(':');
      String code = separator < 0 ? info : info.substring(0, separator);
      return BUSINESS_REJECTIONS.contains(code) ? code : null;
   }
}
